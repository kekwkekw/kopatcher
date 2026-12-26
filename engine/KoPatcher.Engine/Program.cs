using System.Diagnostics;
using System.IO.Compression;
using System.Text.Json;
using AsmResolver.DotNet.Builder;
using AsmResolver.PE.Builder;
using AssetRipper.Primitives;
using Cpp2IL.Core;
using Cpp2IL.Core.Api;
using Cpp2IL.Core.OutputFormats;
using Il2CppInterop.Common;
using Il2CppInterop.Generator;
using Il2CppInterop.Generator.Runners;
using LemonLoader.Patcher.Core;
using Microsoft.Extensions.Logging;
using AssemblyDefinition = AsmResolver.DotNet.AssemblyDefinition;
using CppLogger = Cpp2IL.Core.Logging.Logger;

namespace KoPatcher.Engine;

internal static class Program
{
    private sealed record PatchJobRequest(
        string ApkPath,
        string OutputApkPath,
        string LoaderZipPath,
        string? ModZipPath,
        string UnityVersion,
        string TargetPackageName,
        bool RemoveOtherAbis,
        string UnityCacheDir,
        string? DeploymentProfile = "production",
        string[]? DeploymentRules = null
    );

    private sealed record PatchJobResult(bool Success, string Stage, string? OutputApkPath, string? Error);

    public static int Main(string[] args)
    {
        if (args.Length != 1)
        {
            Console.Error.WriteLine("Usage: KoPatcher.Engine <request.json>");
            return 1;
        }

        var requestPath = Path.GetFullPath(args[0]);
        var jobDir = Path.GetDirectoryName(requestPath)!;
        var resultPath = Path.Combine(jobDir, "result.json");
        var stage = "Init";

        void ReportStage(string nextStage, TextWriter log)
        {
            stage = nextStage;
            log.WriteLine($"[Stage] {nextStage}");
            var tmp = Path.Combine(jobDir, "stage.tmp");
            File.WriteAllText(tmp, nextStage);
            File.Move(tmp, Path.Combine(jobDir, "stage.txt"), true);
        }

        using var log = TextWriter.Synchronized(
            new StreamWriter(Path.Combine(jobDir, "engine.log"), append: false) { AutoFlush = true }
        );
        Console.SetOut(log);
        Console.SetError(log);

        try
        {
            var timer = Stopwatch.StartNew();
            var request = JsonSerializer.Deserialize<PatchJobRequest>(File.ReadAllText(requestPath))
                ?? throw new InvalidDataException("Empty patch job request.");

            log.WriteLine($"KoPatcher.Engine starting for {request.TargetPackageName} (Unity {request.UnityVersion})");

            // 1. Extract IL2CPP inputs from stock APK
            ReportStage("ExtractIl2Cpp", log);
            var genDir = Path.Combine(jobDir, "gen");
            Directory.CreateDirectory(genDir);
            var soPath = Path.Combine(genDir, "libil2cpp.so");
            var metaPath = Path.Combine(genDir, "global-metadata.dat");
            using (var apk = ZipFile.OpenRead(request.ApkPath))
            {
                ExtractSingleEntry(apk, "lib/arm64-v8a/libil2cpp.so", soPath);
                ExtractSingleEntry(apk, "assets/bin/Data/Managed/Metadata/global-metadata.dat", metaPath);
            }

            // 2. Fetch or reuse cached Unity stripped BCL dependencies
            ReportStage("DownloadUnityLibs", log);
            var unityDir = Path.Combine(genDir, "unity");
            var progress = new InlineProgress(m => log.WriteLine($"[{m.Kind}] {m.Text}"));
            UnityDependenciesPipeline.RunAsync(
                new UnityDependenciesRequest
                {
                    UnityVersion = request.UnityVersion,
                    OutputPath = unityDir,
                    CachePath = request.UnityCacheDir
                },
                progress
            ).GetAwaiter().GetResult();

            // 3. Generate dummy declaration assemblies via Cpp2IL (low-memory Android mode)
            ReportStage("Cpp2IL", log);
            var dummyDir = Path.Combine(genDir, "dummy");
            Directory.CreateDirectory(dummyDir);
            RunCpp2Il(soPath, metaPath, UnityVersion.Parse(request.UnityVersion), dummyDir, log);
            GC.Collect();
            GC.WaitForPendingFinalizers();
            GC.Collect();
            DeleteFileSafe(metaPath, log);

            // 4. Generate Il2CppInterop assemblies (single-threaded for mobile RAM stability)
            ReportStage("Il2CppInterop", log);
            var interopDir = Path.Combine(genDir, "interop");
            Directory.CreateDirectory(interopDir);
            RunIl2CppInterop(soPath, dummyDir, unityDir, interopDir, log);
            GC.Collect();
            GC.WaitForPendingFinalizers();
            GC.Collect();
            DeleteFileSafe(soPath, log);
            DeleteDirSafe(dummyDir, log);
            DeleteDirSafe(unityDir, log);

            // 5. Extract deployment ZIP (GCMod / game mod) if provided
            string? deploymentDir = null;
            if (!string.IsNullOrWhiteSpace(request.ModZipPath) && File.Exists(request.ModZipPath))
            {
                ReportStage("ExtractMod", log);
                deploymentDir = Path.Combine(jobDir, "deployment");
                ExtractSafeArchive(request.ModZipPath, deploymentDir);
            }

            // 6. Run LemonLoader.Patcher.Core pipeline
            ReportStage("PatchApk", log);
            var policies = DeploymentPolicyOptions.Create(
                request.DeploymentProfile ?? "default",
                request.DeploymentRules ?? []
            );
            new ApkPatchPipeline(
                new PatchRequest
                {
                    InputPath = request.ApkPath,
                    OutputPath = request.OutputApkPath,
                    ReleasePath = request.LoaderZipPath,
                    RuntimeVariant = "android",
                    RemoveOtherAbis = request.RemoveOtherAbis,
                    TargetPackageName = request.TargetPackageName,
                    InteropInputPath = interopDir,
                    DeploymentPath = deploymentDir,
                    DeploymentPolicies = policies
                },
                progress
            ).RunAsync().GetAwaiter().GetResult();
            DeleteDirSafe(interopDir, log);
            DeleteDirSafe(deploymentDir, log);
            GC.Collect();
            GC.WaitForPendingFinalizers();
            GC.Collect();

            log.WriteLine($"Completed successfully in {timer.Elapsed.TotalSeconds:F1}s");
            WriteResult(resultPath, new PatchJobResult(true, "UnsignedApkReady", request.OutputApkPath, null));
            return 0;
        }
        catch (Exception ex)
        {
            if (ex.GetBaseException() is OutOfMemoryException) GC.Collect();
            log.WriteLine($"[ERROR] {ex}");
            WriteResult(resultPath, new PatchJobResult(false, stage, null, ex.Message + "\n" + ex));
            return 1;
        }
    }

    private static void DeleteFileSafe(string? path, TextWriter log)
    {
        if (string.IsNullOrEmpty(path)) return;
        try { File.Delete(path); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            log.WriteLine($"[Cleanup] {path}: {ex.Message}");
        }
    }

    private static void DeleteDirSafe(string? path, TextWriter log)
    {
        if (string.IsNullOrEmpty(path)) return;
        try { Directory.Delete(path, recursive: true); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            log.WriteLine($"[Cleanup] {path}: {ex.Message}");
        }
    }

    private static void RunCpp2Il(string soPath, string metaPath, UnityVersion unityVersion, string dummyDir, TextWriter log)
    {
        CppLogger.InfoLog += (m, s) => log.Write($"[Cpp2IL/{s}] {m}");
        CppLogger.WarningLog += (m, s) => log.Write($"[Cpp2IL/W/{s}] {m}");
        CppLogger.ErrorLog += (m, s) => log.Write($"[Cpp2IL/E/{s}] {m}");

        var written = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var fileBuilder = new ManagedPEFileBuilder();
        void WriteAssembly(AssemblyDefinition assembly)
        {
            var module = assembly.ManifestModule!;
            var name = module.Name?.ToString() ?? "";
            if (!name.EndsWith(".dll", StringComparison.OrdinalIgnoreCase) || !written.Add(name))
                return;
            var image = module.ToPEImage(new ManagedPEImageBuilder());
            fileBuilder.CreateFile(image).Write(Path.Combine(dummyDir, name));
        }

        new Cpp2IlCorePlugin().OnLoad();
        var format = new AsmResolverDllOutputFormatEmpty();
        var layers = new List<Cpp2IlProcessingLayer>
        {
            ProcessingLayerRegistry.GetById("attributeanalyzer"),
            ProcessingLayerRegistry.GetById("attributeinjector")
        };
        Cpp2IlApi.RuntimeOptions = new Cpp2IlRuntimeArgs
        {
            LowMemoryMode = true,
            OutputFormats = [format],
            ProcessingLayersToRun = layers
        };
        format.OnOutputFormatSelected();
        try
        {
            Cpp2IlApi.InitializeLibCpp2Il(soPath, metaPath, unityVersion);
            var context = Cpp2IlApi.CurrentAppContext
                ?? throw new InvalidOperationException("Cpp2IL context failed to initialize.");
            foreach (var layer in layers.ToArray())
                layer.PreProcess(context, layers);
            foreach (var layer in layers)
                layer.Process(context);
            List<AssemblyDefinition> remaining = context.MetadataVersion >= 29
                ? [format.BuildAssemblyDeclarations(context, WriteAssembly)]
                : format.BuildAssemblies(context, includeMethodBodies: false);
            foreach (var assembly in remaining)
                WriteAssembly(assembly);
        }
        finally
        {
            Cpp2IlApi.ResetInternalState();
        }
    }

    private static void RunIl2CppInterop(string soPath, string dummyDir, string unityDir, string interopDir, TextWriter log)
    {
        var opts = new GeneratorOptions
        {
            SourcePaths = Directory.EnumerateFiles(dummyDir, "*.dll")
                .OrderBy(p => Path.GetFileName(p), StringComparer.OrdinalIgnoreCase)
                .ToArray(),
            OutputDir = interopDir,
            UnityBaseLibsDir = unityDir,
            GameAssemblyPath = soPath,
            NoXrefCache = true,
            Il2CppPrefixMode = GeneratorOptions.PrefixMode.OptOut,
            Parallel = false
        };
        Il2CppInteropGenerator.Create(opts)
            .AddLogger(new SimpleLogger(log))
            .AddInteropAssemblyGenerator()
            .Run();

        if (Directory.GetFiles(interopDir, "*.dll").Length == 0)
            throw new InvalidOperationException("Il2CppInterop produced no assemblies.");
    }

    private static void ExtractSingleEntry(ZipArchive archive, string entryName, string destPath)
    {
        var entry = archive.GetEntry(entryName)
            ?? throw new FileNotFoundException($"Missing entry in APK: {entryName}");
        using var input = entry.Open();
        using var output = File.Create(destPath);
        input.CopyTo(output);
    }

    private static void ExtractSafeArchive(string zipPath, string destDir)
    {
        Directory.CreateDirectory(destDir);
        var fullRoot = Path.GetFullPath(destDir) + Path.DirectorySeparatorChar;
        using var archive = ZipFile.OpenRead(zipPath);
        foreach (var entry in archive.Entries)
        {
            var target = Path.GetFullPath(Path.Combine(destDir, entry.FullName));
            if (!target.StartsWith(fullRoot, StringComparison.OrdinalIgnoreCase))
                throw new InvalidDataException($"Unsafe zip entry: {entry.FullName}");
            if (entry.FullName.EndsWith('/'))
            {
                Directory.CreateDirectory(target);
            }
            else
            {
                Directory.CreateDirectory(Path.GetDirectoryName(target)!);
                entry.ExtractToFile(target, overwrite: true);
            }
        }
    }

    private static void WriteResult(string path, PatchJobResult result)
    {
        var tmp = path + ".tmp";
        File.WriteAllText(tmp, JsonSerializer.Serialize(result));
        File.Move(tmp, path, true);
    }

    private sealed class InlineProgress(Action<PatcherMessage> report) : IProgress<PatcherMessage>
    {
        public void Report(PatcherMessage value) => report(value);
    }

    private sealed class SimpleLogger(TextWriter log) : ILogger
    {
        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;
        public bool IsEnabled(LogLevel logLevel) => logLevel >= LogLevel.Warning;
        public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception? exception, Func<TState, Exception?, string> formatter)
        {
            if (!IsEnabled(logLevel)) return;
            log.WriteLine($"[Interop/{logLevel}] {formatter(state, exception)}");
            if (exception != null) log.WriteLine(exception);
        }
    }
}

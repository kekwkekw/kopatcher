using Il2CppInterop.Common;
using Il2CppInterop.Common.XrefScans;
using Il2CppInterop.Generator.Contexts;
using Il2CppInterop.Generator.MetadataAccess;
using Il2CppInterop.Generator.Passes;
using Il2CppInterop.Generator.Utils;
using Microsoft.Extensions.Logging;

namespace Il2CppInterop.Generator.Runners;

public static class InteropAssemblyGenerator
{
    public static Il2CppInteropGenerator AddInteropAssemblyGenerator(this Il2CppInteropGenerator gen)
    {
        return gen.AddRunner<InteropAssemblyGeneratorRunner>();
    }
}

internal class InteropAssemblyGeneratorRunner : IRunner
{
    public void Run(GeneratorOptions options)
    {
        if (options.Source != null && options.SourcePaths != null)
            throw new ArgumentException("Source and SourcePaths are mutually exclusive.");
        if (!(options.Source?.Any() ?? options.SourcePaths?.Any() ?? false))
        {
            Console.WriteLine("No input specified; use -h for help");
            return;
        }

        if (string.IsNullOrEmpty(options.OutputDir))
        {
            Console.WriteLine("No target dir specified; use -h for help");
            return;
        }

        if (!Directory.Exists(options.OutputDir))
            Directory.CreateDirectory(options.OutputDir);

        RewriteGlobalContext rewriteContext;
        IIl2CppMetadataAccess gameAssemblies;
        IMetadataAccess unityAssemblies;

        using (new TimingCookie("Reading assemblies"))
        {
            gameAssemblies = options.SourcePaths != null
                ? new AssemblyMetadataAccess(options.SourcePaths.Select(path => !options.Parallel && options.NoXrefCache
                    ? new OwnedSerializedModule(path).Assembly!
                    : AsmResolver.DotNet.AssemblyDefinition.FromFile(path, createRuntimeContext: false)))
                : new AssemblyMetadataAccess(options.Source!);
        }

        if (!string.IsNullOrEmpty(options.UnityBaseLibsDir))
            using (new TimingCookie("Reading unity assemblies"))
            {
                unityAssemblies = new AssemblyMetadataAccess(Directory.EnumerateFiles(options.UnityBaseLibsDir, "*.dll"));
            }
        else
            unityAssemblies = NullMetadataAccess.Instance;

        using (new TimingCookie("Creating rewrite assemblies"))
        {
            rewriteContext = new RewriteGlobalContext(options, gameAssemblies, unityAssemblies);
        }

        try
        {
            Pass15GenerateMemberContexts.HasObfuscatedMethods = false;
            Generate(rewriteContext, options);
        }
        finally
        {
            Pass81FillUnstrippedMethodBodies.ClearPending();
            Pass16ScanMethodRefs.MapOfCallers = new Dictionary<long, List<XrefInstance>>();
            Pass16ScanMethodRefs.NonDeadMethods = [];
            Pass15GenerateMemberContexts.HasObfuscatedMethods = false;
            rewriteContext.Dispose();
        }
    }

    private static void Generate(RewriteGlobalContext rewriteContext, GeneratorOptions options)
    {
        using (new TimingCookie("Computing renames"))
        {
            Pass05CreateRenameGroups.DoPass(rewriteContext);
        }

        using (new TimingCookie("Creating typedefs"))
        {
            Pass10CreateTypedefs.DoPass(rewriteContext);
        }

        using (new TimingCookie("Computing struct blittability"))
        {
            Pass11ComputeTypeSpecifics.DoPass(rewriteContext);
        }

        using (new TimingCookie("Filling typedefs"))
        {
            Pass12FillTypedefs.DoPass(rewriteContext);
        }

        using (new TimingCookie("Filling generic constraints"))
        {
            Pass13FillGenericConstraints.DoPass(rewriteContext);
        }

        if (!options.Parallel && options.NoXrefCache)
        {
            GeneratePartitioned(rewriteContext, options);
            return;
        }

        using (new TimingCookie("Creating members"))
        {
            Pass15GenerateMemberContexts.DoPass(rewriteContext, !options.Parallel);
        }

        using (new TimingCookie("Scanning method cross-references"))
        {
            Pass16ScanMethodRefs.DoPass(rewriteContext, options);
        }

        using (new TimingCookie("Finalizing method declarations"))
        {
            Pass18FinalizeMethodContexts.DoPass(rewriteContext);
        }

        Logger.Instance.LogInformation("{DeadMethodsCount} total potentially dead methods", Pass18FinalizeMethodContexts.TotalPotentiallyDeadMethods);

        using (new TimingCookie("Filling method parameters"))
        {
            Pass19CopyMethodParameters.DoPass(rewriteContext, !options.Parallel);
        }

        using (new TimingCookie("Creating static constructors"))
        {
            Pass20GenerateStaticConstructors.DoPass(rewriteContext, !options.Parallel);
        }

        using (new TimingCookie("Creating value type fields"))
        {
            Pass21GenerateValueTypeFields.DoPass(rewriteContext);
        }

        using (new TimingCookie("Creating enums"))
        {
            Pass22GenerateEnums.DoPass(rewriteContext);
        }

        using (new TimingCookie("Creating IntPtr constructors"))
        {
            Pass23GeneratePointerConstructors.DoPass(rewriteContext);
        }

        using (new TimingCookie("Creating non-blittable struct constructors"))
        {
            Pass25GenerateNonBlittableValueTypeDefaultCtors.DoPass(rewriteContext);
        }

        using (new TimingCookie("Creating generic method static constructors"))
        {
            Pass30GenerateGenericMethodStoreConstructors.DoPass(rewriteContext);
        }

        using (new TimingCookie("Creating field accessors"))
        {
            if (options.Parallel) Pass40GenerateFieldAccessors.DoPass(rewriteContext);
            else Pass40GenerateFieldAccessors.Defer(rewriteContext);
        }

        if (options.Parallel)
        {
            using var timing = new TimingCookie("Filling methods");
            Pass50GenerateMethods.DoPass(rewriteContext);
        }

        using (new TimingCookie("Generating implicit conversions"))
        {
            Pass60AddImplicitConversions.DoPass(rewriteContext);
        }

        using (new TimingCookie("Implementing awaiters"))
        {
            Pass61ImplementAwaiters.DoPass(rewriteContext);
        }

        using (new TimingCookie("Creating properties"))
        {
            Pass70GenerateProperties.DoPass(rewriteContext);
        }

        if (options.UnityBaseLibsDir != null)
        {
            using (new TimingCookie("Unstripping types"))
            {
                Pass79UnstripTypes.DoPass(rewriteContext);
            }

            using (new TimingCookie("Unstripping fields"))
            {
                Pass80UnstripFields.DoPass(rewriteContext);
            }

            using (new TimingCookie("Unstripping methods"))
            {
                Pass80UnstripMethods.DoPass(rewriteContext);
            }

            if (options.Parallel)
            {
                using var timing = new TimingCookie("Unstripping method bodies");
                Pass81FillUnstrippedMethodBodies.DoPass(rewriteContext);
            }
        }
        else
        {
            Logger.Instance.LogWarning("Not performing unstripping as unity libs are not specified");
        }

        // Breaks .net runtime
        //using (new TimingCookie("Generating forwarded types"))
        //{
        //    Pass89GenerateForwarders.DoPass(rewriteContext);
        //}

        using (new TimingCookie("Writing xref cache"))
        {
            Pass89GenerateMethodXrefCache.DoPass(rewriteContext, options);
        }

        using (new TimingCookie("Clearing static data"))
        {
            Pass16ScanMethodRefs.MapOfCallers = new Dictionary<long, List<XrefInstance>>();
            Pass16ScanMethodRefs.NonDeadMethods = [];
        }

        var pointerMap = options.Parallel ? null : new Dictionary<AssemblyRewriteContext, (long Address, int Token)[]>();
        using (new TimingCookie("Writing assemblies"))
        {
            // Serial generation keeps invocation IL for only the assembly currently being written.
            Pass90WriteToDisk.DoPass(rewriteContext, options,
                streamMethods: !options.Parallel, completed: pointerMap == null ? null : (assembly, tokens) =>
                {
                    pointerMap.Add(assembly, Pass91GenerateMethodPointerMap.Capture(assembly, tokens));
                    foreach (var type in assembly.Types) type.ReleaseWrittenMembers();
                });
        }

        using (new TimingCookie("Writing method pointer map"))
        {
            Pass91GenerateMethodPointerMap.DoPass(rewriteContext, options, pointerMap);
        }

        Logger.Instance.LogInformation("Done!");

    }

    public void Dispose() { }

    private static void GeneratePartitioned(RewriteGlobalContext context, GeneratorOptions options)
    {
        using (new TimingCookie("Creating shared field catalog"))
        {
            foreach (var assembly in context.Assemblies)
                foreach (var type in assembly.Types) type.AddFields(true);
            Pass21GenerateValueTypeFields.DoPass(context.Assemblies, true, false);
            Pass22GenerateEnums.DoPass(context);
        }
        using (new TimingCookie("Scanning method cross-references"))
            Pass16ScanMethodRefs.ScanOriginalMethods(context, options);
        var hasObfuscatedMethods = Pass15GenerateMemberContexts.HasObfuscatedMethods;
        if (options.UnityBaseLibsDir != null)
        {
            using (new TimingCookie("Unstripping type dependencies"))
                Pass79UnstripTypes.DoPass(context);
            using (new TimingCookie("Unstripping shared fields"))
                Pass80UnstripFields.DoPass(context);
        }

        // Only these small corlib types supply methods consumed by later delegate
        // conversions and awaiters. The rest of corlib can be compacted normally.
        context.CorLib.GetTypeByName("System.Action").RetainWrittenMethods = true;
        context.CorLib.GetTypeByName("System.Delegate").RetainWrittenMethods = true;
        var pointerMap = new Dictionary<AssemblyRewriteContext, (long Address, int Token)[]>();
        var ordered = context.Assemblies.OrderBy(assembly => assembly == context.CorLib ? 0 : 1)
            .ThenBy(assembly => assembly.Types.Sum(type => (long)type.OriginalType.Methods.Count)).ToArray();
        using (new TimingCookie("Writing assemblies"))
            foreach (var assembly in ordered)
            {
                Logger.Instance.LogInformation("Generating assembly {Assembly}", assembly.NewAssembly.Name?.ToString());
                var current = new[] { assembly };
                foreach (var type in assembly.Types) type.AddMethods();
                Pass15GenerateMemberContexts.HasObfuscatedMethods = hasObfuscatedMethods;
                Pass18FinalizeMethodContexts.DoPass(current);
                Pass19CopyMethodParameters.DoPass(current, true);
                Pass20GenerateStaticConstructors.DoPass(current, true);
                Pass21GenerateValueTypeFields.DoPass(current, false, true);
                Pass23GeneratePointerConstructors.DoPass(current);
                Pass25GenerateNonBlittableValueTypeDefaultCtors.DoPass(current);
                Pass30GenerateGenericMethodStoreConstructors.DoPass(current);
                Pass40GenerateFieldAccessors.Defer(current);
                Pass60AddImplicitConversions.DoPass(assembly);
                Pass61ImplementAwaiters.DoPass(context, current);
                Pass70GenerateProperties.DoPass(current);
                if (options.UnityBaseLibsDir != null)
                {
                    Pass80UnstripMethods.DoPass(assembly);
                }
                var nativeTokens = assembly.Types.SelectMany(type => type.Methods).Where(method => method.Rva != 0)
                    .Select(method => (method.Rva, method.NewMethod)).ToArray();
                foreach (var type in assembly.Types)
                    foreach (var method in type.Methods) method.ReleaseInputAttributes();
                Pass90WriteToDisk.DoPass(context, options, true, (completed, tokens) =>
                {
                    pointerMap.Add(completed, nativeTokens.Select(method =>
                        (method.Rva, tokens[method.NewMethod].ToInt32())).ToArray());
                    foreach (var type in completed.Types)
                    {
                        type.ReleaseWrittenMembers();
                        type.ReleaseInputMethods();
                    }
                }, current);
                context.MethodStartAddresses.Clear();
            }
        Pass89GenerateMethodXrefCache.DoPass(context, options);
        Pass91GenerateMethodPointerMap.DoPass(context, options, pointerMap);
        Logger.Instance.LogInformation("Done!");
    }
}

using System.Runtime.ExceptionServices;
using System.Runtime.Versioning;
using AsmResolver;
using AsmResolver.DotNet;
using AsmResolver.DotNet.Builder;
using AsmResolver.DotNet.Code;
using AsmResolver.DotNet.Signatures;
using AsmResolver.PE.Builder;
using AsmResolver.PE.DotNet.Metadata.Tables;
using Il2CppInterop.Common;
using Il2CppInterop.Generator.Contexts;
using Il2CppInterop.Generator.Utils;
using Microsoft.Extensions.Logging;

namespace Il2CppInterop.Generator.Passes;

public static class Pass90WriteToDisk
{
    public static void DoPass(RewriteGlobalContext context, GeneratorOptions options)
        => DoPass(context, options, false);

    internal static void DoPass(RewriteGlobalContext context, GeneratorOptions options, bool streamMethods,
        Action<AssemblyRewriteContext, ITokenMapping>? completed = null,
        IEnumerable<AssemblyRewriteContext>? assemblies = null)
    {
        var targetAttributeConstructor = typeof(TargetFrameworkAttribute).GetConstructor([typeof(string)]);

        foreach (var asmContext in assemblies ?? context.Assemblies)
        {
            var module = asmContext.NewAssembly.ManifestModule!;

            // Add TargetFrameworkAttribute to the assembly.
            {
                var importedConstructor = (ICustomAttributeType)module.DefaultImporter.ImportMethod(targetAttributeConstructor);

                CustomAttribute targetFrameworkAttribute = new(importedConstructor, new());

                CustomAttributeArgument fixedArgument = new(module.CorLibTypeFactory.String, module.OriginalTargetRuntime.ToString());
                targetFrameworkAttribute.Signature!.FixedArguments.Add(fixedArgument);

                CustomAttributeNamedArgument namedArgument = new(
                    CustomAttributeArgumentMemberType.Property,
                    nameof(TargetFrameworkAttribute.FrameworkDisplayName),
                    module.CorLibTypeFactory.String,
                    new(module.CorLibTypeFactory.String, CorlibReferences.TargetFrameworkName));
                targetFrameworkAttribute.Signature.NamedArguments.Add(namedArgument);

                asmContext.NewAssembly.CustomAttributes.Add(targetFrameworkAttribute);
            }

            // Rewrite corlib references.
            foreach (var reference in module.AssemblyReferences)
            {
                // System.Private.CoreLib needs rewriting because references can get created during the rewrite process.
                // mscorlib and netstandard are included for completeness.
                if (reference.Name?.Value is "System.Private.CoreLib" or "mscorlib" or "netstandard")
                {
                    CorlibReferences.RewriteCorlibReference(reference);
                    continue;
                }
            }
        }

        var assembliesToProcess = (assemblies ?? context.Assemblies)
            .Where(it => !options.AdditionalAssembliesBlacklist.Contains(it.NewAssembly.Name!));
        var unstrippedBodies = streamMethods ? Pass81FillUnstrippedMethodBodies.TakeBodyFactories() : null;
        var restored = 0;
        var failed = 0;

        void Processor(AssemblyRewriteContext assemblyContext)
        {
            foreach (var type in assemblyContext.Types) type.MaterializePointerFields();
            if (streamMethods) Pass40GenerateFieldAccessors.Materialize(assemblyContext);
            var module = assemblyContext.NewAssembly.ManifestModule!;
            foreach (var type in module.GetAllTypes())
                foreach (var method in type.Methods)
                {
                    method.CilMethodBody?.Instructions.OptimizeMacros();
                    if (completed == null) module.TokenAllocator.AssignNextAvailableToken(method);
                }
            var factory = new DotNetDirectoryFactory();
            if (streamMethods)
                factory.MethodBodySerializer = new StreamingMethodBodySerializer(assemblyContext, factory.MethodBodySerializer, method =>
                {
                    if (!unstrippedBodies!.TryGetValue(method, out var fill)) return;
                    if (fill()) restored++; else failed++;
                    unstrippedBodies.Remove(method);
                }, completed != null);
            var image = new ManagedPEImageBuilder(factory, PreservingErrorListener.Instance).CreateImage(module);
            if (image.HasFailed) throw new MetadataBuilderException("Construction of the PE image failed.");
            if (factory.MethodBodySerializer is StreamingMethodBodySerializer serializer) serializer.CompleteType();
            new ManagedPEFileBuilder().CreateFile(image.ConstructedImage!).Write(
                Path.Combine(options.OutputDir ?? ".", $"{assemblyContext.NewAssembly.Name}.dll"));
            // The completion callback snapshots final tokens before releasing members.
            if (streamMethods)
            {
                foreach (var type in module.GetAllTypes())
                    foreach (var method in type.Methods)
                        method.CilMethodBody = null;
                Pass40GenerateFieldAccessors.Release(assemblyContext);
            }
            completed?.Invoke(assemblyContext, image.TokenMapping);
        }
        if (options.Parallel)
        {
            Parallel.ForEach(assembliesToProcess, Processor);
        }
        else
        {
            // Keep rename/declaration order unchanged; only the final emission order
            // varies. Compact small completed models before the largest PE is built.
            var ordered = completed == null ? assembliesToProcess : assembliesToProcess.OrderBy(assembly =>
                assembly.Types.Sum(type => (long)type.Methods.Count() + 2L * type.Fields.Count()));
            foreach (var assemblyRewriteContext in ordered)
            {
                Processor(assemblyRewriteContext);
            }
        }
        if (streamMethods)
            Logger.Instance.LogInformation("IL unstrip statistics: {MethodsSucceeded} successful, {MethodsFailed} failed", restored, failed);
    }

    private sealed class PreservingErrorListener : IErrorListener
    {
        internal static readonly PreservingErrorListener Instance = new();
        public void MarkAsFatal() => ThrowErrorListener.Instance.MarkAsFatal();
        public void RegisterException(Exception exception) => ExceptionDispatchInfo.Capture(exception).Throw();
    }

    private sealed class StreamingMethodBodySerializer : IMethodBodySerializer
    {
        private readonly Dictionary<MethodDefinition, MethodRewriteContext> methods = new();
        private readonly Dictionary<MethodDefinition, (FieldRewriteContext Field, PropertyDefinition Property, bool Getter)> accessors = new();
        private TypeDefinition? currentType;
        private readonly AssemblyRewriteContext assembly;
        private readonly IMethodBodySerializer writer;
        private readonly Action<MethodDefinition> restoreBody;
        private readonly bool consumeDeclarations;
        private MethodBodySerializationContext? bodyContext;

        internal StreamingMethodBodySerializer(AssemblyRewriteContext assembly, IMethodBodySerializer writer,
            Action<MethodDefinition> restoreBody, bool consumeDeclarations)
        {
            this.assembly = assembly;
            this.writer = writer;
            this.restoreBody = restoreBody;
            this.consumeDeclarations = consumeDeclarations;
        }

        private void ReleaseSerializedDeclarations(MethodDefinition pending)
        {
            // All earlier method rows/bodies are encoded. Keep the pending method's
            // parameters/attributes and generic-parameter declarations for the builder.
            foreach (var type in assembly.Types)
            {
                if (type.DeferredAccessorMethodIndex < 0 || type.RetainWrittenMethods) continue;
                foreach (var method in type.NewType.Methods)
                {
                    if (method == pending) continue;
                    var hasParameters = method.Signature is { } signature &&
                        (signature.HasThis || signature.ParameterTypes.Count != 0);
                    method.Signature = null;
                    if (hasParameters) method.Parameters.PullUpdatesFromMethodSignature();
                    foreach (var attribute in method.CustomAttributes) attribute.Signature = null;
                    method.CustomAttributes.Clear();
                    method.ParameterDefinitions.Clear();
                }
            }
        }

        private void SelectType(TypeDefinition? type)
        {
            if (currentType == type) return;
            CompleteType();
            currentType = type;
            methods.Clear();
            accessors.Clear();
            if (type == null || assembly.TryGetContextForNewType(type) is not { } context) return;
            foreach (var method in context.Methods) methods.Add(method.NewMethod, method);
            foreach (var field in context.Fields)
            {
                if (field.AccessorProperty is not { } property) continue;
                accessors.Add(property.GetMethod!, (field, property, true));
                accessors.Add(property.SetMethod!, (field, property, false));
            }
        }

        internal void CompleteType()
        {
            if (currentType != null) assembly.TryGetContextForNewType(currentType)?.ReleaseInputMethods();
            currentType = null;
            methods.Clear();
            accessors.Clear();
        }

        public ISegmentReference SerializeMethodBody(MethodBodySerializationContext context, MethodDefinition method)
        {
            SelectType(method.DeclaringType);
            if (method.IsConstructor && method.IsStatic && method.DeclaringType is { } type &&
                assembly.TryGetContextForNewType(type) is { OriginalType: not null } typeContext && !type.IsEnum)
                Pass20GenerateStaticConstructors.FillBody(typeContext);
            else if (methods.TryGetValue(method, out var rewrite)) Pass50GenerateMethods.GenerateMethod(rewrite);
            else if (accessors.TryGetValue(method, out var accessor))
            {
                if (accessor.Getter) FieldAccessorGenerator.MakeGetter(accessor.Field.OriginalField, accessor.Field, accessor.Property, assembly.Imports);
                else FieldAccessorGenerator.MakeSetter(accessor.Field.OriginalField, accessor.Field, accessor.Property, assembly.Imports);
            }
            else restoreBody(method);
            method.CilMethodBody?.Instructions.OptimizeMacros();
            bodyContext ??= new MethodBodySerializationContext(
                new TransientMetadataTokenProvider((DotNetDirectoryBuffer)context.TokenProvider),
                context.SymbolsProvider, context.ErrorListener);
            var result = writer.SerializeMethodBody(bodyContext, method);
            method.CilMethodBody = null;
            var buffer = (DotNetDirectoryBuffer)context.TokenProvider;
            if (consumeDeclarations && buffer.GetMethodDefinitionToken(method).Rid ==
                buffer.Metadata.TablesStream.GetTable<MethodDefinitionRow>(TableIndex.Method).Count)
                ReleaseSerializedDeclarations(method);
            return result;
        }
    }
}

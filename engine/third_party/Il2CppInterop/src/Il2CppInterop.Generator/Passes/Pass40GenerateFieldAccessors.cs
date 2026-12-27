using AsmResolver.DotNet;
using AsmResolver.DotNet.Signatures;
using AsmResolver.PE.DotNet.Metadata.Tables;
using Il2CppInterop.Generator.Contexts;
using Il2CppInterop.Generator.Utils;

namespace Il2CppInterop.Generator.Passes;

public static class Pass40GenerateFieldAccessors
{
    public static void DoPass(RewriteGlobalContext context)
        => DoPass(context, false);

    internal static void DoPass(RewriteGlobalContext context, bool declareOnly)
    {
        foreach (var assemblyContext in context.Assemblies)
            foreach (var typeContext in assemblyContext.Types)
                Generate(typeContext, declareOnly);
    }

    internal static void Defer(RewriteGlobalContext context)
        => Defer(context.Assemblies);

    internal static void Defer(IEnumerable<AssemblyRewriteContext> assemblies)
    {
        foreach (var assembly in assemblies)
            foreach (var type in assembly.Types)
            {
                var unityType = assembly.GlobalContext.UnityAssemblies.GetTypeByName(assembly.OriginalAssembly.Name!, type.OriginalType.FullName);
                // Unstripping can merge a restored property into an existing field
                // accessor. Keep those declarations available at the original pass.
                if (unityType != null && unityType.Properties.Any(property =>
                    property.Signature!.ParameterTypes.Count == 0 &&
                    type.Fields.Any(field => field.UnmangledName == property.Name)))
                {
                    Generate(type, true);
                    continue;
                }
                type.DeferredAccessorMethodIndex = type.NewType.Methods.Count;
                type.DeferredAccessorPropertyIndex = type.NewType.Properties.Count;
            }
    }

    internal static void Materialize(AssemblyRewriteContext assembly)
    {
        foreach (var type in assembly.Types)
        {
            if (type.DeferredAccessorMethodIndex < 0) continue;
            var methods = type.NewType.Methods;
            var properties = type.NewType.Properties;
            var oldMethodCount = methods.Count;
            var oldPropertyCount = properties.Count;
            Generate(type, true);
            // Preserve the original pass order (and therefore method tokens), even
            // though accessor objects exist only while their assembly is written.
            for (var i = 0; i < methods.Count - oldMethodCount; i++)
            {
                var method = methods[oldMethodCount + i];
                methods.RemoveAt(oldMethodCount + i);
                methods.Insert(type.DeferredAccessorMethodIndex + i, method);
            }
            for (var i = 0; i < properties.Count - oldPropertyCount; i++)
            {
                var property = properties[oldPropertyCount + i];
                properties.RemoveAt(oldPropertyCount + i);
                properties.Insert(type.DeferredAccessorPropertyIndex + i, property);
            }
        }
    }

    internal static void Release(AssemblyRewriteContext assembly)
    {
        foreach (var type in assembly.Types)
        {
            if (type.DeferredAccessorMethodIndex < 0) continue;
            foreach (var field in type.Fields)
            {
                if (field.AccessorProperty is not { } property) continue;
                type.NewType.Methods.Remove(property.GetMethod!);
                type.NewType.Methods.Remove(property.SetMethod!);
                type.NewType.Properties.Remove(property);
                field.AccessorProperty = null;
            }
        }
    }

    private static void Generate(TypeRewriteContext typeContext, bool declareOnly)
    {
        var assemblyContext = typeContext.AssemblyContext;
        foreach (var fieldContext in typeContext.Fields)
        {
            if (typeContext.ComputedTypeSpecifics == TypeRewriteContext.TypeSpecifics.BlittableStruct &&
                !fieldContext.OriginalField.IsStatic) continue;

            var field = fieldContext.OriginalField;
            var unmangleFieldName = fieldContext.UnmangledName;

            var propertyType = assemblyContext.RewriteTypeRef(field.Signature!.FieldType);
            var signature = field.IsStatic
                ? PropertySignature.CreateStatic(propertyType)
                : PropertySignature.CreateInstance(propertyType);
            var property = new PropertyDefinition(unmangleFieldName, PropertyAttributes.None, signature);
            typeContext.NewType.Properties.Add(property);
            fieldContext.AccessorProperty = property;

            FieldAccessorGenerator.MakeGetter(field, fieldContext, property, assemblyContext.Imports, declareOnly);
            FieldAccessorGenerator.MakeSetter(field, fieldContext, property, assemblyContext.Imports, declareOnly);
        }
    }
}

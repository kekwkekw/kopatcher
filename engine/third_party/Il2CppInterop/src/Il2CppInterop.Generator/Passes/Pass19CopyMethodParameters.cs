using AsmResolver.DotNet;
using AsmResolver.PE.DotNet.Metadata.Tables;
using Il2CppInterop.Generator.Contexts;
using Il2CppInterop.Generator.Extensions;

namespace Il2CppInterop.Generator.Passes;

public static class Pass19CopyMethodParameters
{
    public static void DoPass(RewriteGlobalContext context)
        => DoPass(context, false);

    internal static void DoPass(RewriteGlobalContext context, bool deferParameterViews)
        => DoPass(context.Assemblies, deferParameterViews);

    internal static void DoPass(IEnumerable<AssemblyRewriteContext> assemblies, bool deferParameterViews)
    {
        foreach (var assemblyContext in assemblies)
        {
            var context = assemblyContext.GlobalContext;
            foreach (var typeContext in assemblyContext.Types)
            {
                foreach (var methodRewriteContext in typeContext.Methods)
                {
                    var originalMethod = methodRewriteContext.OriginalMethod;
                    var newMethod = methodRewriteContext.NewMethod;

                    for (var index = 0; index < (originalMethod.Signature?.ParameterTypes.Count ?? 0); index++)
                    {
                        var originalName = originalMethod.GetParameterName(index);
                        var newName = originalName.IsObfuscated(context.Options)
                            ? $"param_{index + 1}"
                            : originalName;

                        var originalDefinition = originalMethod.GetParameterDefinition(index);
                        var parameterType = assemblyContext.RewriteTypeRef(originalMethod.Signature!.ParameterTypes[index]);
                        var attributes = NormalizeParameterAttributes(
                            (originalDefinition?.Attributes ?? default) & ~ParameterAttributes.HasFieldMarshal,
                            originalDefinition?.Constant is not null);
                        ParameterDefinition newDefinition;
                        if (deferParameterViews)
                        {
                            newMethod.Signature!.ParameterTypes.Add(parameterType);
                            newDefinition = new ParameterDefinition((ushort)(index + 1), newName, attributes);
                            newMethod.ParameterDefinitions.Add(newDefinition);
                        }
                        else newDefinition = newMethod.AddParameter(parameterType, newName, attributes).Definition!;

                        if (originalMethod.IsParamsArray(index))
                        {
                            newDefinition.Constant = null;
                            newDefinition.IsOptional = true;
                        }
                        else
                        {
                            newDefinition.Constant = originalDefinition?.Constant;
                        }
                    }

                    var paramsMethod = context.CreateParamsMethod(originalMethod, newMethod, assemblyContext.Imports,
                        type => assemblyContext.RewriteTypeRef(type));
                    if (paramsMethod != null) typeContext.NewType.Methods.Add(paramsMethod);
                }
            }
        }
    }

    internal static ParameterAttributes NormalizeParameterAttributes(
        ParameterAttributes attributes,
        bool hasConstant) =>
        hasConstant ? attributes : attributes & ~ParameterAttributes.HasDefault;
}

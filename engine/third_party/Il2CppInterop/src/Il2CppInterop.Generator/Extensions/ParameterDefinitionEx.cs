using AsmResolver.DotNet;
using AsmResolver.DotNet.Collections;
using AsmResolver.DotNet.Signatures;

namespace Il2CppInterop.Generator.Extensions;

internal static class ParameterDefinitionEx
{
    internal static ParameterDefinition? GetParameterDefinition(this MethodDefinition method, int index)
        => method.ParameterDefinitions.FirstOrDefault(parameter => parameter.Sequence == index + 1);

    internal static string GetParameterName(this MethodDefinition method, int index)
        => method.GetParameterDefinition(index)?.Name?.Value ?? $"A_{index + (method.Signature!.HasThis ? 1 : 0)}";

    internal static bool IsParamsArray(this MethodDefinition method, int index)
        => method.Signature!.ParameterTypes[index] is SzArrayTypeSignature &&
           (method.GetParameterDefinition(index)?.CustomAttributes.Any(attribute =>
               attribute.Constructor?.DeclaringType?.FullName == typeof(ParamArrayAttribute).FullName) ?? false);

    public static bool IsParamsArray(this Parameter self)
    {
        return self.ParameterType is SzArrayTypeSignature && (self.Definition?.CustomAttributes.Any(attribute =>
            attribute.Constructor?.DeclaringType?.FullName == typeof(ParamArrayAttribute).FullName) ?? false);
    }
}

using AsmResolver;
using AsmResolver.DotNet;
using AsmResolver.DotNet.Serialized;
using AsmResolver.DotNet.Signatures;
using AsmResolver.IO;
using AsmResolver.PE.DotNet.Metadata.Tables;

namespace Il2CppInterop.Generator.Extensions;

public static class CustomAttributeEx
{
    public static long ExtractOffset(this IHasCustomAttribute originalMethod)
    {
        return ExtractLong(originalMethod, "AddressAttribute", "Offset");
    }

    public static long ExtractRva(this IHasCustomAttribute originalMethod)
    {
        return ExtractLong(originalMethod, "AddressAttribute", "RVA");
    }

    public static long ExtractToken(this IHasCustomAttribute originalMethod)
    {
        return ExtractLong(originalMethod, "TokenAttribute", "Token");
    }

    public static int ExtractFieldOffset(this IHasCustomAttribute originalField)
    {
        return ExtractInt(originalField, "FieldOffsetAttribute", "Offset");
    }

    public static string? GetElementAsString(this CustomAttributeArgument argument)
    {
        return argument.Element as Utf8String ?? argument.Element as string;
    }

    private static string? Extract(this IHasCustomAttribute originalMethod, string attributeName,
        string parameterName)
    {
        var attribute = originalMethod.CustomAttributes.SingleOrDefault(it => it.Constructor?.DeclaringType?.Name == attributeName);
        var signature = attribute?.Signature;
        if (signature is SerializedCustomAttributeSignature &&
            originalMethod is IModuleProvider { ContextModule: SerializedModuleDefinition module })
        {
            // Writing a lazy signature preserves its blob without retaining decoded arguments.
            // It also respects edits when a caller has already initialized the signature.
            using var buffer = new MemoryStream();
            signature.Write(new BlobSerializationContext(new BinaryStreamWriter(buffer),
                module, new OriginalSignatureIndices(module), ThrowErrorListener.Instance, attribute));
            var reader = new BinaryStreamReader(buffer.ToArray());
            signature = CustomAttributeSignature.FromReader(new BlobReaderContext(module.ReaderContext),
                attribute!.Constructor!, reader);
        }
        var field = signature?.NamedArguments.SingleOrDefault(it => it.MemberName == parameterName);

        return field?.Argument.GetElementAsString();
    }

    private static long ExtractLong(this IHasCustomAttribute originalMethod, string attributeName, string parameterName)
    {
        return Convert.ToInt64(Extract(originalMethod, attributeName, parameterName), 16);
    }

    private static int ExtractInt(this IHasCustomAttribute originalMethod, string attributeName, string parameterName)
    {
        return Convert.ToInt32(Extract(originalMethod, attributeName, parameterName), 16);
    }

    private sealed class OriginalSignatureIndices(SerializedModuleDefinition module) : ITypeCodedIndexProvider
    {
        public uint GetTypeDefOrRefIndex(ITypeDefOrRef type, object? diagnosticSource = null)
            => module.ReaderContext.Streams.TablesStream!.GetIndexEncoder(CodedIndex.TypeDefOrRef).EncodeToken(type.MetadataToken);
    }
}

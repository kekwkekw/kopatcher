using AsmResolver.DotNet;
using AsmResolver.DotNet.Builder;
using AsmResolver.DotNet.Code.Cil;
using AsmResolver.DotNet.Signatures;
using AsmResolver.PE.DotNet.Metadata.Tables;

namespace Il2CppInterop.Generator.Utils;

// Body operands need emitted tokens, not a permanent identity-map entry. The
// standard table/blob buffers still encode and deduplicate every metadata row.
internal sealed class TransientMetadataTokenProvider(DotNetDirectoryBuffer buffer)
    : IMetadataTokenProvider, ITypeCodedIndexProvider
{
    public MetadataToken GetMemberReferenceToken(MemberReference member, object? diagnosticSource = null)
    {
        if (member.HasCustomAttributes) return buffer.GetMemberReferenceToken(member, diagnosticSource);
        var parent = member.Parent switch
        {
            TypeDefinition type => GetOrImportTypeDefinitionToken(type, diagnosticSource),
            TypeReference type => GetTypeReferenceToken(type, diagnosticSource),
            TypeSpecification type => GetTypeSpecificationToken(type, diagnosticSource),
            ModuleReference module => buffer.GetModuleReferenceToken(module, diagnosticSource),
            MethodDefinition method => GetOrImportMethodDefinitionToken(method, diagnosticSource),
            null => MetadataToken.Zero,
            _ => throw new ArgumentOutOfRangeException(nameof(member))
        };
        buffer.Metadata.TablesStream.GetDistinctTable<MemberReferenceRow>(TableIndex.MemberRef).TryAdd(
            new MemberReferenceRow(buffer.Metadata.TablesStream.GetIndexEncoder(CodedIndex.MemberRefParent).EncodeToken(parent),
                buffer.Metadata.StringsStream.GetStringIndex(member.Name),
                buffer.Metadata.BlobStream.GetBlobIndex(buffer.Module, this, member.Signature, buffer.ErrorListener, diagnosticSource)), false, out var token);
        return token;
    }

    public MetadataToken GetTypeSpecificationToken(TypeSpecification type, object? diagnosticSource = null)
    {
        if (type.HasCustomAttributes) return buffer.GetTypeSpecificationToken(type, diagnosticSource);
        buffer.Metadata.TablesStream.GetDistinctTable<TypeSpecificationRow>(TableIndex.TypeSpec).TryAdd(
            new TypeSpecificationRow(buffer.Metadata.BlobStream.GetBlobIndex(buffer.Module, this, type.Signature,
                buffer.ErrorListener, diagnosticSource)), false, out var token);
        return token;
    }

    public MetadataToken GetMethodSpecificationToken(MethodSpecification method, object? diagnosticSource = null)
    {
        if (method.HasCustomAttributes) return buffer.GetMethodSpecificationToken(method, diagnosticSource);
        var target = method.Method switch
        {
            MethodDefinition definition => GetOrImportMethodDefinitionToken(definition, diagnosticSource),
            MemberReference reference => GetMemberReferenceToken(reference, diagnosticSource),
            null => MetadataToken.Zero,
            _ => throw new ArgumentOutOfRangeException(nameof(method))
        };
        buffer.Metadata.TablesStream.GetDistinctTable<MethodSpecificationRow>(TableIndex.MethodSpec).TryAdd(
            new MethodSpecificationRow(buffer.Metadata.TablesStream.GetIndexEncoder(CodedIndex.MethodDefOrRef).EncodeToken(target),
                buffer.Metadata.BlobStream.GetBlobIndex(buffer.Module, this, method.Signature, buffer.ErrorListener, diagnosticSource)), false, out var token);
        return token;
    }

    public MetadataToken GetStandAloneSignatureToken(StandAloneSignature signature, object? diagnosticSource = null)
    {
        if (signature.HasCustomAttributes) return buffer.GetStandAloneSignatureToken(signature, diagnosticSource);
        buffer.Metadata.TablesStream.GetDistinctTable<StandAloneSignatureRow>(TableIndex.StandAloneSig).TryAdd(
            new StandAloneSignatureRow(buffer.Metadata.BlobStream.GetBlobIndex(buffer.Module, this, signature.Signature,
                buffer.ErrorListener, diagnosticSource)), false, out var token);
        return token;
    }

    public uint GetTypeDefOrRefIndex(ITypeDefOrRef? type, object? diagnosticSource = null)
    {
        var token = type switch
        {
            TypeDefinition definition => GetOrImportTypeDefinitionToken(definition, diagnosticSource),
            TypeReference reference => GetTypeReferenceToken(reference, diagnosticSource),
            TypeSpecification specification => GetTypeSpecificationToken(specification, diagnosticSource),
            null => MetadataToken.Zero,
            _ => throw new ArgumentOutOfRangeException(nameof(type))
        };
        return buffer.Metadata.TablesStream.GetIndexEncoder(CodedIndex.TypeDefOrRef).EncodeToken(token);
    }

    public MetadataToken GetTypeReferenceToken(TypeReference type, object? diagnosticSource = null)
        => buffer.GetTypeReferenceToken(type, diagnosticSource);
    public MetadataToken GetTypeDefinitionToken(TypeDefinition type, object? diagnosticSource = null)
        => buffer.GetTypeDefinitionToken(type, diagnosticSource);
    public MetadataToken GetOrImportTypeDefinitionToken(TypeDefinition type, object? diagnosticSource = null)
        => buffer.GetOrImportTypeDefinitionToken(type, diagnosticSource);
    public MetadataToken GetFieldDefinitionToken(FieldDefinition field, object? diagnosticSource = null)
        => buffer.GetFieldDefinitionToken(field, diagnosticSource);
    public MetadataToken GetOrImportFieldDefinitionToken(FieldDefinition field, object? diagnosticSource = null)
        => buffer.GetOrImportFieldDefinitionToken(field, diagnosticSource);
    public MetadataToken GetMethodDefinitionToken(MethodDefinition method, object? diagnosticSource = null)
        => buffer.GetMethodDefinitionToken(method, diagnosticSource);
    public MetadataToken GetOrImportMethodDefinitionToken(MethodDefinition method, object? diagnosticSource = null)
        => buffer.GetOrImportMethodDefinitionToken(method, diagnosticSource);
    public MetadataToken GetAssemblyReferenceToken(AssemblyReference assembly, object? diagnosticSource = null)
        => buffer.GetAssemblyReferenceToken(assembly, diagnosticSource);
    public uint GetUserStringIndex(string value) => buffer.GetUserStringIndex(value);
}

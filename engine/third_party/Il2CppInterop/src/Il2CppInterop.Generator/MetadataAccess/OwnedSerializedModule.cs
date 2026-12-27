using System.Diagnostics.CodeAnalysis;
using AsmResolver.DotNet;
using AsmResolver.DotNet.Serialized;
using AsmResolver.PE;
using AsmResolver.PE.DotNet.Metadata.Tables;

namespace Il2CppInterop.Generator.MetadataAccess;

// Type/field identities remain stable globally. Members consumed by one output
// assembly are cached weakly so clearing their owning lists actually releases them.
internal sealed class OwnedSerializedModule : SerializedModuleDefinition
{
    private readonly Dictionary<MetadataToken, WeakReference<IMetadataMember>> members = new();

    internal OwnedSerializedModule(string path)
        : base(PEImage.FromFile(path), new ModuleReaderParameters(Path.GetDirectoryName(path))) { }

    public override bool TryLookupMember(MetadataToken token, [NotNullWhen(true)] out IMetadataMember? member)
    {
        if (token.Table is not (TableIndex.Method or TableIndex.Param or TableIndex.Property or
            TableIndex.Event or TableIndex.MethodSemantics or TableIndex.CustomAttribute or
            TableIndex.GenericParam or TableIndex.GenericParamConstraint))
            return base.TryLookupMember(token, out member);

        if (members.TryGetValue(token, out var weak) && weak.TryGetTarget(out member)) return true;
        var tables = ReaderContext.Streams.TablesStream!;
        var index = checked((int)token.Rid - 1);
        if (index < 0 || index >= tables.GetTable(token.Table).Count)
        {
            member = null;
            return false;
        }
        member = token.Table switch
        {
            TableIndex.Method => new SerializedMethodDefinition(ReaderContext, token, tables.GetTable<MethodDefinitionRow>()[index]),
            TableIndex.Param => new SerializedParameterDefinition(ReaderContext, token, tables.GetTable<ParameterDefinitionRow>()[index]),
            TableIndex.Property => new SerializedPropertyDefinition(ReaderContext, token, tables.GetTable<PropertyDefinitionRow>()[index]),
            TableIndex.Event => new SerializedEventDefinition(ReaderContext, token, tables.GetTable<EventDefinitionRow>()[index]),
            TableIndex.MethodSemantics => new SerializedMethodSemantics(ReaderContext, token, tables.GetTable<MethodSemanticsRow>()[index]),
            TableIndex.CustomAttribute => new SerializedCustomAttribute(ReaderContext, token, tables.GetTable<CustomAttributeRow>()[index]),
            TableIndex.GenericParam => new SerializedGenericParameter(ReaderContext, token, tables.GetTable<GenericParameterRow>()[index]),
            TableIndex.GenericParamConstraint => new SerializedGenericParameterConstraint(ReaderContext, token, tables.GetTable<GenericParameterConstraintRow>()[index]),
            _ => throw new InvalidOperationException()
        };
        if (weak == null) members.Add(token, new WeakReference<IMetadataMember>(member));
        else weak.SetTarget(member);
        return true;
    }
}

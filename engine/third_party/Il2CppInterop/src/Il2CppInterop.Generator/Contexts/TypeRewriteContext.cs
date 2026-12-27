using System.Diagnostics;
using AsmResolver.DotNet;
using AsmResolver.DotNet.Signatures;
using AsmResolver.PE.DotNet.Metadata.Tables;
using Il2CppInterop.Generator.Extensions;
using Il2CppInterop.Generator.MetadataAccess;
using Il2CppInterop.Generator.Utils;

namespace Il2CppInterop.Generator.Contexts;

[DebuggerDisplay($"{{{nameof(GetDebuggerDisplay)}(),nq}}")]
public class TypeRewriteContext
{
    public enum TypeSpecifics
    {
        NotComputed,
        Computing,
        ReferenceType,
        BlittableStruct,
        NonBlittableStruct
    }

    public readonly AssemblyRewriteContext AssemblyContext;

    private readonly Dictionary<FieldDefinition, FieldRewriteContext> myFieldContexts = new();
    private readonly Dictionary<MethodDefinition, MethodRewriteContext> myMethodContexts = new();
    private readonly Dictionary<string, MethodRewriteContext> myMethodContextsByName = new();
    public readonly TypeDefinition NewType;

    public readonly bool OriginalNameWasObfuscated;
#nullable disable
    // OriginalType is null for unstripped types, but we don't want to warn anywhere,
    // including in the constructor, so we disable all null tracking for this field.
    public readonly TypeDefinition OriginalType;
#nullable enable

    public TypeSpecifics ComputedTypeSpecifics;

    internal int DeferredAccessorMethodIndex = -1;
    internal int DeferredAccessorPropertyIndex;
    internal int DeferredPointerFieldIndex = -1;
    internal bool RetainWrittenMethods;
    internal bool MembersPending;
    private List<IMemberDefinition>? writtenSyntheticMembers;

    public TypeRewriteContext(AssemblyRewriteContext assemblyContext, TypeDefinition? originalType,
        TypeDefinition newType)
    {
        AssemblyContext = assemblyContext ?? throw new ArgumentNullException(nameof(assemblyContext));
        OriginalType = originalType;
        NewType = newType ?? throw new ArgumentNullException(nameof(newType));

        if (OriginalType == null) return;

        OriginalNameWasObfuscated = OriginalType.Name != NewType.Name;
        if (OriginalNameWasObfuscated)
            NewType.CustomAttributes.Add(new CustomAttribute(
                (ICustomAttributeType)assemblyContext.Imports.ObfuscatedNameAttributector.Value,
                new CustomAttributeSignature(new CustomAttributeArgument(assemblyContext.Imports.Module.String(), GetNativeTypeName(OriginalType)))));

        if (!OriginalType.IsValueType())
            ComputedTypeSpecifics = TypeSpecifics.ReferenceType;
        else if (OriginalType.IsEnum)
            ComputedTypeSpecifics = TypeSpecifics.BlittableStruct;
        else if (OriginalType.HasGenericParameters())
            ComputedTypeSpecifics = TypeSpecifics.NonBlittableStruct; // not reference type, covered by first if
    }

    // Keep the native-name contract independent of AsmResolver 6 nested namespace formatting.
    private static string GetNativeTypeName(TypeDefinition type) => type.DeclaringType is { } parent
        ? GetNativeTypeName(parent) + "+" + type.Name
        : type.FullName;

    // These are initialized in AddMembers, which is called from an early rewrite pass.
    public IFieldDescriptor ClassPointerFieldRef { get; private set; } = null!;
    public ITypeDefOrRef SelfSubstitutedRef { get; private set; } = null!;

    public IEnumerable<FieldRewriteContext> Fields => myFieldContexts.Values;
    public IEnumerable<MethodRewriteContext> Methods => myMethodContexts.Values;

    internal void ReleaseWrittenMembers()
    {
        if (DeferredAccessorMethodIndex < 0 || RetainWrittenMethods) return;
        foreach (var method in Methods)
        {
            if (method.GenericInstantiationsStore is { } store)
                NewType.NestedTypes.Remove(store);
            if (method.PointerFieldDefinition is { } pointer) NewType.Fields.Remove(pointer);
        }
        if (writtenSyntheticMembers != null)
        {
            foreach (var member in writtenSyntheticMembers)
                if (member is FieldDefinition field) NewType.Fields.Remove(field);
                else if (member is TypeDefinition type) NewType.NestedTypes.Remove(type);
            writtenSyntheticMembers = null;
        }
        foreach (var field in Fields)
        {
            if (field.PointerFieldDefinition is { } pointer) NewType.Fields.Remove(pointer);
            field.PointerFieldDefinition = null;
        }
        myMethodContexts.Clear();
        myMethodContextsByName.Clear();
        NewType.Methods.Clear();
        NewType.Properties.Clear();
        // Later restored IL still resolves real fields, including restored static
        // constants and native-layout fields. Keep that catalog intact.
    }

    internal void ReleaseInputMethods()
    {
        if (OriginalType?.DeclaringModule is not OwnedSerializedModule || RetainWrittenMethods) return;
        // Output definitions remain untouched while the PE builder consumes them.
        // Only the numeric pointer-map snapshot and synthetic-definition identities
        // are needed after the last body of this type has been serialized.
        if (DeferredAccessorMethodIndex >= 0)
        {
            foreach (var method in Methods)
            {
                if (method.PointerFieldDefinition is { } pointer)
                    (writtenSyntheticMembers ??= new()).Add(pointer);
                if (method.GenericInstantiationsStore is { } store)
                    (writtenSyntheticMembers ??= new()).Add(store);
            }
            myMethodContexts.Clear();
            myMethodContextsByName.Clear();
        }
        OriginalType.Methods.Clear();
        OriginalType.Properties.Clear();
        OriginalType.Events.Clear();
        OriginalType.MethodImplementations.Clear();
    }

    public void AddMembers()
        => AddMembers(false);

    internal void AddMembers(bool deferPointerFields)
    {
        AddFields(deferPointerFields);
        AddMethods();
    }

    internal void AddFields(bool deferPointerFields)
    {
        MembersPending = true;
        if (NewType.HasGenericParameters())
        {
            var genericInstanceType = new GenericInstanceTypeSignature(NewType, NewType.IsValueType());
            foreach (var newTypeGenericParameter in NewType.GenericParameters)
                genericInstanceType.TypeArguments.Add(newTypeGenericParameter.ToTypeSignature());
            SelfSubstitutedRef = NewType.DeclaringModule!.DefaultImporter.ImportTypeSignature(genericInstanceType).ToTypeDefOrRef();
            var genericTypeRef = new GenericInstanceTypeSignature(
                AssemblyContext.Imports.Il2CppClassPointerStore.ToTypeDefOrRef(),
                AssemblyContext.Imports.Il2CppClassPointerStore.IsValueType(),
                [SelfSubstitutedRef.ToTypeSignature(NewType.IsValueType())]);
            ClassPointerFieldRef = ReferenceCreator.CreateFieldReference("NativeClassPtr", AssemblyContext.Imports.Module.IntPtr(),
                NewType.DeclaringModule.DefaultImporter.ImportType(genericTypeRef.ToTypeDefOrRef()));
        }
        else
        {
            SelfSubstitutedRef = NewType;
            var genericTypeRef = new GenericInstanceTypeSignature(
                AssemblyContext.Imports.Il2CppClassPointerStore.ToTypeDefOrRef(),
                AssemblyContext.Imports.Il2CppClassPointerStore.IsValueType());
            if (OriginalType.ToTypeSignature().IsPrimitive() || OriginalType.FullName == "System.String")
                genericTypeRef.TypeArguments.Add(
                    NewType.DeclaringModule!.ImportCorlibReference(OriginalType.FullName));
            else
                genericTypeRef.TypeArguments.Add(SelfSubstitutedRef.ToTypeSignature(NewType.IsValueType()));
            ClassPointerFieldRef = ReferenceCreator.CreateFieldReference("NativeClassPtr", AssemblyContext.Imports.Module.IntPtr(),
                NewType.DeclaringModule!.DefaultImporter.ImportType(genericTypeRef.ToTypeDefOrRef()));
        }

        if (OriginalType.IsEnum) return;

        if (deferPointerFields) DeferredPointerFieldIndex = NewType.Fields.Count;

        var renamedFieldCounts = new Dictionary<string, int>();

        foreach (var originalTypeField in OriginalType.Fields)
            myFieldContexts[originalTypeField] = new FieldRewriteContext(this, originalTypeField, renamedFieldCounts);
    }

    internal IEnumerable<MethodDefinition> OriginalMethods => OriginalType.Methods.Where(method =>
        !(method.IsStatic && method.IsConstructor) &&
        !(method.IsConstructor && method.Signature?.ParameterTypes is [CorLibTypeSignature { ElementType: ElementType.I }]));

    internal void AddMethods()
    {
        MembersPending = false;
        if (OriginalType.IsEnum) return;
        var hasExtensionMethods = false;

        foreach (var originalTypeMethod in OriginalMethods)
        {
            var methodRewriteContext = new MethodRewriteContext(this, originalTypeMethod);
            myMethodContexts[originalTypeMethod] = methodRewriteContext;
            myMethodContextsByName[originalTypeMethod.Name!] = methodRewriteContext;

            if (methodRewriteContext.HasExtensionAttribute) hasExtensionMethods = true;
        }

        if (hasExtensionMethods)
            NewType.CustomAttributes.Add(new CustomAttribute(AssemblyContext.Imports.Module.ExtensionAttributeCtor()));
    }

    public FieldRewriteContext GetFieldByOldField(FieldDefinition field)
    {
        return myFieldContexts[field];
    }

    internal void MaterializePointerFields()
    {
        if (DeferredPointerFieldIndex < 0) return;
        var index = DeferredPointerFieldIndex;
        foreach (var field in Fields) NewType.Fields.Insert(index++, field.MaterializePointerField());
        foreach (var method in Methods) NewType.Fields.Insert(index++, method.MaterializePointerField());
        DeferredPointerFieldIndex = -1;
    }

    public MethodRewriteContext GetMethodByOldMethod(MethodDefinition method)
    {
        return myMethodContexts[method];
    }

    public MethodRewriteContext? TryGetMethodByOldMethod(MethodDefinition method)
    {
        return myMethodContexts.TryGetValue(method, out var result) ? result : null;
    }

    public MethodRewriteContext? TryGetMethodByName(string name)
    {
        return myMethodContextsByName.TryGetValue(name, out var result) ? result : null;
    }

    public MethodRewriteContext? TryGetMethodByUnityAssemblyMethod(MethodDefinition method)
    {
        foreach (var methodRewriteContext in myMethodContexts)
        {
            var originalMethod = methodRewriteContext.Value.OriginalMethod;
            if (originalMethod.Name != method.Name) continue;
            var originalParameters = originalMethod.Signature?.ParameterTypes ?? Array.Empty<TypeSignature>();
            var unityParameters = method.Signature?.ParameterTypes ?? Array.Empty<TypeSignature>();
            if (originalParameters.Count != unityParameters.Count) continue;
            var badMethod = false;
            for (var i = 0; i < originalParameters.Count; i++)
                if (originalParameters[i].FullName != unityParameters[i].FullName)
                {
                    badMethod = true;
                    break;
                }

            if (badMethod) continue;

            return methodRewriteContext.Value;
        }

        return null;
    }

    public FieldRewriteContext? TryGetFieldByUnityAssemblyField(FieldDefinition field)
    {
        foreach (var fieldRewriteContext in myFieldContexts)
        {
            var originalField = fieldRewriteContext.Value.OriginalField;
            if (originalField.Name != field.Name) continue;

            if (originalField.Signature?.FieldType.FullName != field.Signature?.FieldType.FullName)
                continue;

            return fieldRewriteContext.Value;
        }

        return null;
    }

    private string GetDebuggerDisplay()
    {
        return NewType.FullName;
    }
}

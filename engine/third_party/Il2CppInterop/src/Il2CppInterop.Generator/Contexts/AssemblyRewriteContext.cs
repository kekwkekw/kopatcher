using System.Diagnostics;
using AsmResolver.DotNet;
using AsmResolver.DotNet.Signatures;
using Il2CppInterop.Generator.Extensions;
using Il2CppInterop.Generator.Utils;

namespace Il2CppInterop.Generator.Contexts;

[DebuggerDisplay($"{{{nameof(GetDebuggerDisplay)}(),nq}}")]
public class AssemblyRewriteContext
{
    public readonly RewriteGlobalContext GlobalContext;

    public readonly RuntimeAssemblyReferences Imports;
    private readonly Dictionary<string, TypeRewriteContext> myNameTypeMap = new();
    private readonly Dictionary<TypeDefinition, TypeRewriteContext> myNewTypeMap = new();

    private readonly Dictionary<TypeDefinition, TypeRewriteContext> myOldTypeMap = new();
    private readonly Dictionary<TypeDefinition, ITypeDefOrRef> myImportedTypes = new();
    public readonly AssemblyDefinition NewAssembly;

    public readonly AssemblyDefinition OriginalAssembly;

    public AssemblyRewriteContext(RewriteGlobalContext globalContext, AssemblyDefinition originalAssembly,
        AssemblyDefinition newAssembly)
    {
        OriginalAssembly = originalAssembly;
        NewAssembly = newAssembly;
        GlobalContext = globalContext;

        Imports = globalContext.ImportsMap.GetOrCreate(newAssembly.ManifestModule!,
            mod => new RuntimeAssemblyReferences(mod, globalContext));
    }

    public IEnumerable<TypeRewriteContext> Types => myOldTypeMap.Values;

    public TypeRewriteContext GetContextForOriginalType(TypeDefinition type)
    {
        return myOldTypeMap[type];
    }

    public TypeRewriteContext? TryGetContextForOriginalType(TypeDefinition type)
    {
        return myOldTypeMap.TryGetValue(type, out var result) ? result : null;
    }

    public TypeRewriteContext GetContextForNewType(TypeDefinition type)
    {
        return myNewTypeMap[type];
    }

    internal TypeRewriteContext? TryGetContextForNewType(TypeDefinition type)
        => myNewTypeMap.TryGetValue(type, out var context) ? context : null;

    public void RegisterTypeRewrite(TypeRewriteContext context)
    {
        if (context.OriginalType != null)
            myOldTypeMap[context.OriginalType] = context;
        myNewTypeMap[context.NewType] = context;
        myNameTypeMap[(context.OriginalType ?? context.NewType).FullName] = context;
    }

    public void RegisterTypeRewrite(TypeRewriteContext context, string originalFullName)
    {
        RegisterTypeRewrite(context);
        myNameTypeMap[originalFullName] = context;
    }

    public IMethodDefOrRef RewriteMethodRef(IMethodDefOrRef methodRef)
    {
        var runtime = methodRef.ContextModule?.RuntimeContext;
        var newType = GlobalContext.GetNewTypeForOriginal(methodRef.DeclaringType!.Resolve(runtime));
        if (methodRef.Resolve(runtime, out var originalMethod) != ResolutionStatus.Success)
            throw new InvalidOperationException($"Could not resolve {methodRef.FullName}");
        var newMethod = newType.GetMethodByOldMethod(originalMethod!).NewMethod;
        return NewAssembly.ManifestModule!.DefaultImporter.ImportMethod(newMethod);
    }

    public ITypeDefOrRef RewriteTypeRef(ITypeDescriptor typeRef)
    {
        return RewriteTypeRef(typeRef?.ToTypeSignature(typeRef.ContextModule?.RuntimeContext)).ToTypeDefOrRef();
    }

    public TypeSignature RewriteTypeRef(TypeSignature? typeRef)
    {
        if (typeRef == null)
            return Imports.Il2CppObjectBase;

        var sourceModule = NewAssembly.ManifestModule!;

        if (typeRef is ArrayBaseTypeSignature arrayType)
        {
            if (arrayType.Rank != 1)
                return Imports.Il2CppObjectBase;

            var elementType = arrayType.BaseType;
            if (elementType.FullName == "System.String")
                return Imports.Il2CppStringArray;

            var convertedElementType = RewriteTypeRef(elementType);
            if (elementType is GenericParameterSignature)
                return new GenericInstanceTypeSignature(Imports.Il2CppArrayBase.ToTypeDefOrRef(), false, [convertedElementType]);

            return new GenericInstanceTypeSignature(convertedElementType.IsValueType()
                    ? Imports.Il2CppStructArray.ToTypeDefOrRef()
                    : Imports.Il2CppReferenceArray.ToTypeDefOrRef(), false, [convertedElementType]);
        }

        if (typeRef is GenericParameterSignature genericParameter)
        {
            return new GenericParameterSignature(sourceModule, genericParameter.ParameterType, genericParameter.Index);
        }

        if (typeRef is ByReferenceTypeSignature byRef)
            return new ByReferenceTypeSignature(RewriteTypeRef(byRef.BaseType));

        if (typeRef is PointerTypeSignature pointerType)
            return new PointerTypeSignature(RewriteTypeRef(pointerType.BaseType));

        if (typeRef is GenericInstanceTypeSignature genericInstance)
        {
            var genericType = RewriteTypeRef(genericInstance.GenericType.ToTypeSignature(genericInstance.IsValueType)).ToTypeDefOrRef();
            var newRef = new GenericInstanceTypeSignature(genericType, genericType.IsValueType());
            foreach (var originalParameter in genericInstance.TypeArguments)
                newRef.TypeArguments.Add(RewriteTypeRef(originalParameter));

            return newRef;
        }

        var fullName = typeRef.FullName;
        if (typeRef.IsPrimitive() || fullName == "System.TypedReference")
            return sourceModule.ImportCorlibReference(fullName);

        if (fullName == "System.Void")
            return Imports.Module.Void();

        if (fullName == "System.String")
            return Imports.Module.String();

        var target = fullName is "System.Object" or "System.Attribute"
            ? GlobalContext.GetAssemblyByName("mscorlib").GetTypeByName(fullName).NewType
            : GlobalContext.GetNewTypeForOriginal(typeRef.Resolve(typeRef.ContextModule?.RuntimeContext)).NewType;
        if (target.DeclaringModule == sourceModule) return target.ToTypeSignature();
        if (!myImportedTypes.TryGetValue(target, out var imported))
        {
            imported = sourceModule.DefaultImporter.ImportType(target);
            myImportedTypes.Add(target, imported);
        }
        return imported.ToTypeSignature(target.IsValueType);
    }

    public TypeRewriteContext GetTypeByName(string name)
    {
        return myNameTypeMap[name];
    }

    public TypeRewriteContext? TryGetTypeByName(string name)
    {
        return myNameTypeMap.TryGetValue(name, out var result) ? result : null;
    }

    private string GetDebuggerDisplay()
    {
        return NewAssembly.FullName;
    }
}

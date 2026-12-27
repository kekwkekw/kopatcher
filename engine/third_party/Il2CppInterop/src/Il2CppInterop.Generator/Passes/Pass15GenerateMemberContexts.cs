using Il2CppInterop.Generator.Contexts;

namespace Il2CppInterop.Generator.Passes;

public static class Pass15GenerateMemberContexts
{
    public static bool HasObfuscatedMethods;

    public static void DoPass(RewriteGlobalContext context)
        => DoPass(context, false);

    internal static void DoPass(RewriteGlobalContext context, bool deferPointerFields)
    {
        foreach (var assemblyContext in context.Assemblies)
            foreach (var typeContext in assemblyContext.Types)
                typeContext.AddMembers(deferPointerFields);
    }
}

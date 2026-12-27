param([string]$Dotnet = "dotnet", [string]$NuGetConfig)
$ErrorActionPreference = "Stop"
Push-Location $PSScriptRoot
try {
    $extra = @()
    if ($NuGetConfig) { $extra = @("--configfile", $NuGetConfig) }
    & $Dotnet build src/Il2CppInterop.Generator/Il2CppInterop.Generator.csproj `
        --disable-build-servers -f netstandard2.1 -c Release --artifacts-path ./artifacts `
        -p:GeneratePackageOnBuild=false -p:ContinuousIntegrationBuild=true `
        -p:SourceRevisionId=22d3804f6f492ff1678b703339bcf7f46e4dfb71 `
        -p:UseSharedCompilation=false -p:EnableSourceControlManagerQueries=false -p:EnableSourceLink=false @extra
    if ($LASTEXITCODE) { throw "Generator build failed ($LASTEXITCODE)" }
    Get-FileHash src/bin/Il2CppInterop.Generator/Il2CppInterop.*.dll
} finally {
    Pop-Location
}

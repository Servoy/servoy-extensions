<#
.SYNOPSIS
    Shows which Maven dependencies/plugins/properties of the extensions project can be updated.

.DESCRIPTION
    Runs the versions-maven-plugin reports (already configured in com.servoy.extensions/pom.xml)
    against the com.servoy.extensions module. Pre-releases (alpha, beta, rc, milestone, cr) are
    ignored through the plugin's <ignoredVersions> configuration in the pom.
    Minor/incremental updates are shown by default; major updates only with -AllowMajor.
    Read only: nothing in the poms is changed.

    NOTE: artifacts that ONLY publish milestone releases (e.g. a file upload library) will
    not show up as updatable, because their milestones are filtered out.

.PARAMETER AllowMajor
    Also report major version updates.

.PARAMETER Offline
    Use only the local repository (no remote lookups).

.EXAMPLE
    ./check-dependency-updates.ps1
    ./check-dependency-updates.ps1 -AllowMajor
#>
param(
    [switch]$AllowMajor,
    [switch]$Offline
)

$ErrorActionPreference = 'Stop'
$root = $PSScriptRoot
$module = Join-Path $root 'com.servoy.extensions'
if (-not (Test-Path (Join-Path $module 'pom.xml'))) {
    throw "com.servoy.extensions/pom.xml not found next to this script ($root)"
}

$common = @('-B', '-f', (Join-Path $module 'pom.xml'), "-DallowMajorUpdates=$($AllowMajor.IsPresent.ToString().ToLower())", '-DallowMinorUpdates=true')
if ($Offline) { $common += '-o' }

$goals = @(
    @{ Title = 'Dependency updates'; Goal = 'versions:display-dependency-updates' },
    @{ Title = 'Plugin updates';     Goal = 'versions:display-plugin-updates' },
    @{ Title = 'Property updates';   Goal = 'versions:display-property-updates' }
)

foreach ($g in $goals) {
    Write-Host ''
    Write-Host ('=== ' + $g.Title + ' ===') -ForegroundColor Cyan
    $out = & mvn @common $g.Goal 2>&1
    $exit = $LASTEXITCODE
    # keep it readable: only the update lines (" x -> y") and any error
    $lines = $out | Where-Object { $_ -match '\s->\s' -or $_ -match 'ERROR' -or $_ -match 'No dependencies|No plugin|No property|newer versions' }
    $lines | ForEach-Object { ($_ -replace '^\[(INFO|ERROR|WARNING)\]\s*', '') }
    if ($exit -ne 0) {
        Write-Host "mvn exited with code $exit. Servoy 2026.x SNAPSHOT bundles may not be resolvable from the CLI (see AGENTS.md section 3)." -ForegroundColor Yellow
    }
}

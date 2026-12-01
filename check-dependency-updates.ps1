<#
.SYNOPSIS
    Shows which Maven dependencies/plugins/properties of this project can be updated.

.DESCRIPTION
    Runs the versions-maven-plugin reports (configured in the project pom) against the project.
    Pre-releases (alpha, beta, rc, milestone, cr) are ignored through the plugin's
    <ignoredVersions> configuration in the pom.
    Minor/incremental updates are shown by default; major updates only with -AllowMajor.
    Read only: nothing in the poms is changed.

    The pom is located automatically: a pom.xml next to this script, otherwise the first
    sub directory that has a pom.xml. If that directory has a Maven wrapper (mvnw.cmd) it is used,
    otherwise mvn from the PATH.

    The output is cleaned up: wrapped lines (very long artifact names) are re-joined, imported BOM
    dependency management is not expanded, and for plugins only the highest available version is
    shown (the plugin report also lists older versions for older Maven levels).

    NOTE: artifacts that ONLY publish milestone releases will not show up as updatable,
    because their milestones are filtered out.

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

$moduleDir = $null
if (Test-Path (Join-Path $root 'pom.xml')) {
    $moduleDir = $root
} else {
    $moduleDir = Get-ChildItem -Path $root -Directory |
        Where-Object { $_.Name -ne 'target' -and (Test-Path (Join-Path $_.FullName 'pom.xml')) } |
        Select-Object -First 1 -ExpandProperty FullName
}
if (-not $moduleDir) {
    throw "No pom.xml found in $root or one of its sub directories"
}
Write-Host "Using pom in $moduleDir" -ForegroundColor DarkGray

$mvn = 'mvn'
$wrapper = Join-Path $moduleDir 'mvnw.cmd'
if ($IsLinux -or $IsMacOS) { $wrapper = Join-Path $moduleDir 'mvnw' }
if (Test-Path $wrapper) { $mvn = $wrapper }

$common = @('-B', '-f', (Join-Path $moduleDir 'pom.xml'), "-DallowMajorUpdates=$($AllowMajor.IsPresent.ToString().ToLower())", '-DallowMinorUpdates=true')
if ($Offline) { $common += '-o' }

# compares two version strings part by part (numeric when possible)
function Compare-Ver([string]$a, [string]$b) {
    $pa = $a -split '[.\-]'
    $pb = $b -split '[.\-]'
    for ($i = 0; $i -lt [Math]::Max($pa.Count, $pb.Count); $i++) {
        $x = if ($i -lt $pa.Count) { $pa[$i] } else { '0' }
        $y = if ($i -lt $pb.Count) { $pb[$i] } else { '0' }
        $nx = 0L; $ny = 0L
        if ([long]::TryParse($x, [ref]$nx) -and [long]::TryParse($y, [ref]$ny)) {
            if ($nx -ne $ny) { return [Math]::Sign($nx - $ny) }
        } else {
            $c = [string]::CompareOrdinal($x, $y)
            if ($c -ne 0) { return [Math]::Sign($c) }
        }
    }
    return 0
}

$goals = @(
    @{ Title = 'Dependency updates'; Goal = 'versions:display-dependency-updates'; Extra = @('-DprocessDependencyManagement=false', '-DprocessDependencyManagementTransitive=false'); Dedupe = $false },
    @{ Title = 'Plugin updates';     Goal = 'versions:display-plugin-updates';     Extra = @(); Dedupe = $true },
    @{ Title = 'Property updates';   Goal = 'versions:display-property-updates';   Extra = @(); Dedupe = $false }
)

foreach ($g in $goals) {
    Write-Host ''
    Write-Host ('=== ' + $g.Title + ' ===') -ForegroundColor Cyan
    $out = & $mvn @common @($g.Extra) $g.Goal 2>&1
    $exit = $LASTEXITCODE

    $clean = @($out | ForEach-Object { ($_ -replace '^\[(INFO|ERROR|WARNING)\]\s*', '').TrimEnd() })

    # re-join lines that were wrapped by maven: "name ......" followed by "cur -> new"
    $joined = New-Object System.Collections.Generic.List[string]
    for ($i = 0; $i -lt $clean.Count; $i++) {
        $line = $clean[$i]
        if ($line -match '^\S+\s+\.{2,}$' -and ($i + 1) -lt $clean.Count -and $clean[$i + 1] -match '^\s*\S+\s+->\s+\S+$') {
            $joined.Add($line + ' ' + $clean[$i + 1].Trim())
            $i++
        } elseif ($line -match '\s->\s' -or $line -match 'ERROR' -or $line -match 'No dependencies|No plugin|No property|newer versions') {
            $joined.Add($line)
        }
    }

    if ($g.Dedupe) {
        # keep only the highest available version per plugin
        $best = [ordered]@{}
        $other = New-Object System.Collections.Generic.List[string]
        foreach ($line in $joined) {
            if ($line -match '^(\S+)\s+\.+\s+(\S+)\s+->\s+(\S+)$') {
                $name = $Matches[1]
                # skip "updates" that are really older than the current version
                if ((Compare-Ver $Matches[3] $Matches[2]) -le 0) { continue }
                if (-not $best.Contains($name) -or (Compare-Ver $Matches[3] $best[$name].New) -gt 0) {
                    $best[$name] = @{ Line = $line; New = $Matches[3] }
                }
            } else {
                $other.Add($line)
            }
        }
        $other | Select-Object -Unique | ForEach-Object { $_ }
        $best.Values | ForEach-Object { $_.Line }
    } else {
        $joined | Select-Object -Unique | ForEach-Object { $_ }
    }

    if ($exit -ne 0) {
        Write-Host "mvn exited with code $exit. Some (SNAPSHOT) artifacts may not be resolvable from the CLI." -ForegroundColor Yellow
    }
}

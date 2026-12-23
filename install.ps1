# Builds the plugin, puts it into Rider and gives the AI tools the skill. Run it again after pulling changes.
param(
  [string]$Rider = (& "$PSScriptRoot\rider.ps1"),
  [string]$Plugins,
  [string[]]$SkillFolders = @("$env:USERPROFILE\.agents\skills", "$env:USERPROFILE\.claude\skills"))
$ErrorActionPreference = 'Stop'
if (-not $Plugins) { $Plugins = "$env:APPDATA\JetBrains\$((Get-Content "$Rider\product-info.json" -Raw | ConvertFrom-Json).dataDirectoryName)\plugins" }
& "$PSScriptRoot\build.ps1" -Rider $Rider

# Links instead of copies, so that editing or pulling the skill here is enough.
foreach ($Folder in $SkillFolders) {
  $Link = Join-Path $Folder 'ai-diff-viewer'
  $Existing = Get-Item $Link -Force -ErrorAction SilentlyContinue
  if ($Existing -and -not $Existing.LinkType) { Write-Warning "$Link is a real folder, so it was left alone. Move it away and run this again."; continue }
  if ($Existing) { $Existing.Delete() }
  New-Item -ItemType Directory -Force $Folder | Out-Null
  New-Item -ItemType Junction -Path $Link -Target "$PSScriptRoot\skill" | Out-Null
}
if (-not (Get-Command node -ErrorAction SilentlyContinue)) { Write-Warning 'The skill needs Node.js, which was not found.' }

$Installed = Join-Path $Plugins 'ai-diff-viewer'
if (Test-Path $Installed) {
  # A running Rider locks the old version.
  if (Get-Process rider64 -ErrorAction SilentlyContinue) { Write-Output 'Waiting for Rider to close...' }
  while (Get-Process rider64 -ErrorAction SilentlyContinue) { Start-Sleep -Milliseconds 500 }
  Remove-Item -LiteralPath $Installed -Recurse -Force
}
New-Item -ItemType Directory -Force $Plugins | Out-Null
Expand-Archive -LiteralPath "$PSScriptRoot\build\ai-diff-viewer.zip" -DestinationPath $Plugins -Force
Write-Output 'AI Diff Viewer is installed. Open Rider now, or restart it if it is open.'

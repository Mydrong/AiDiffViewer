# Compiles against the installed Rider with its bundled javac; no Gradle or downloads.
param([string]$Rider = (& "$PSScriptRoot\rider.ps1"))
$ErrorActionPreference = 'Stop'
$Out = Join-Path $PSScriptRoot 'build'
$Classes = Join-Path $Out 'classes'
$Lib = Join-Path $Out 'plugin\ai-diff-viewer\lib'
if (Test-Path $Out) { Remove-Item $Out -Recurse -Force }
New-Item -ItemType Directory -Force $Classes, $Lib | Out-Null

$Jars = Get-ChildItem "$Rider\lib", "$Rider\plugins\vcs-git\lib", "$Rider\plugins\platform-vcs-plugin\lib" -Recurse -Filter *.jar
$Sources = Get-ChildItem "$PSScriptRoot\src" -Recurse -Filter *.java
$ArgFile = Join-Path $Out 'javac.args'
$Lines = @('-proc:none', '-nowarn', '-encoding UTF-8', '--release 21', "-d `"$($Classes -replace '\\','/')`"",
  "-cp `"$(($Jars.FullName -join ';') -replace '\\','/')`"") + ($Sources.FullName | ForEach-Object { "`"$($_ -replace '\\','/')`"" })
[IO.File]::WriteAllLines($ArgFile, $Lines)
& "$Rider\jbr\bin\javac.exe" "@$ArgFile"
if ($LASTEXITCODE -ne 0) { throw 'Compile failed' }

Copy-Item "$PSScriptRoot\resources\*" $Classes -Recurse
Add-Type -AssemblyName System.IO.Compression, System.IO.Compression.FileSystem
function Write-Zip([string]$Folder, [string]$Path) {
  $Zip = [IO.Compression.ZipFile]::Open($Path, 'Create')
  try {
    Get-ChildItem $Folder -Recurse -File | ForEach-Object {
      $Name = $_.FullName.Substring($Folder.Length + 1) -replace '\\', '/'
      [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($Zip, $_.FullName, $Name) | Out-Null
    }
  } finally { $Zip.Dispose() }
}
Write-Zip $Classes (Join-Path $Lib 'ai-diff-viewer.jar')
Write-Zip (Join-Path $Out 'plugin') (Join-Path $Out 'ai-diff-viewer.zip')
Write-Output "Built $Out\ai-diff-viewer.zip"

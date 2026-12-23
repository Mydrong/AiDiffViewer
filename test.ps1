# Runs the checks that need no IDE. Build first with build.ps1.
param([string]$Rider = (& "$PSScriptRoot\rider.ps1"))
$ErrorActionPreference = 'Stop'
$Out = Join-Path $PSScriptRoot 'build\test'
New-Item -ItemType Directory -Force $Out | Out-Null
$Cp = "$PSScriptRoot\build\classes;$Rider\lib\*"
& "$Rider\jbr\bin\javac.exe" -proc:none -nowarn --release 21 -d $Out -cp $Cp (Get-ChildItem "$PSScriptRoot\test" -Recurse -Filter *.java).FullName
if ($LASTEXITCODE -ne 0) { throw 'Test compile failed' }
& "$Rider\jbr\bin\java.exe" -cp "$Out;$Cp" dev.aidiffviewer.ReviewTest
exit $LASTEXITCODE

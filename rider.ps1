# Finds the newest installed Rider. Pass -Rider <folder> to the other scripts when it is somewhere else.
$Found = Get-ChildItem "$env:LOCALAPPDATA\Programs\Rider*\product-info.json", "$env:ProgramFiles\JetBrains\*Rider*\product-info.json" -ErrorAction SilentlyContinue |
  Sort-Object { [version](Get-Content $_.FullName -Raw | ConvertFrom-Json).version } | Select-Object -Last 1
if (-not $Found) { throw 'Rider was not found. Run this again with -Rider <its folder>.' }
$Found.DirectoryName

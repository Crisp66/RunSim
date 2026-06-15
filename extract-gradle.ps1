$ErrorActionPreference = "Continue"
$baseDir = "$env:USERPROFILE\.gradle\wrapper\dists\gradle-8.7-bin\d3gh22x6tjj3q8q9q4g0e0j6f"
$zipPath = "$baseDir\gradle-8.7-bin.zip"
Write-Host "Base dir: $baseDir"
Write-Host "Zip exists: $(Test-Path $zipPath)"
Write-Host "Extracting..."
Expand-Archive -Path $zipPath -DestinationPath $baseDir -Force
Write-Host "Extraction done"
$extracted = Get-ChildItem $baseDir -Directory
$extracted | ForEach-Object { Write-Host "  Subdir: $($_.FullName)" }
$markerOk = "$baseDir\gradle-8.7-bin.zip.ok"
$markerLck = "$baseDir\gradle-8.7-bin.zip.lck"
"" | Out-File -FilePath $markerOk -Encoding ASCII -Force
"" | Out-File -FilePath $markerLck -Encoding ASCII -Force
Write-Host "Markers created"
Get-ChildItem $baseDir | Select-Object Name

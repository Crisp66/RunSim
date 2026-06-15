# 生成 PNG 启动图标
Add-Type -AssemblyName System.Drawing

$projectRoot = "e:\solo code\RunSim"
$resDir = "$projectRoot\app\src\main\res"

$icons = @(
    @{ Path = "$resDir\mipmap-mdpi\ic_launcher.png"; Size = 48 },
    @{ Path = "$resDir\mipmap-hdpi\ic_launcher.png"; Size = 72 },
    @{ Path = "$resDir\mipmap-xhdpi\ic_launcher.png"; Size = 96 },
    @{ Path = "$resDir\mipmap-xxhdpi\ic_launcher.png"; Size = 144 }
)

foreach ($icon in $icons) {
    $dir = Split-Path -Parent $icon.Path
    New-Item -ItemType Directory -Path $dir -Force | Out-Null
    $sz = $icon.Size
    $bmp = New-Object System.Drawing.Bitmap($sz, $sz)
    $g = [System.Drawing.Graphics]::FromImage($bmp)
    $g.SmoothingMode = 'AntiAlias'
    $bgBrush = New-Object System.Drawing.SolidBrush([System.Drawing.Color]::FromArgb(255, 25, 118, 210))
    $g.FillEllipse($bgBrush, 0, 0, $sz, $sz)
    $whitePen = New-Object System.Drawing.Pen([System.Drawing.Color]::White, [float]($sz / 8))
    $g.DrawLine($whitePen, [int]($sz*0.3), [int]($sz*0.35), [int]($sz*0.3), [int]($sz*0.7))
    $g.DrawLine($whitePen, [int]($sz*0.3), [int]($sz*0.5), [int]($sz*0.7), [int]($sz*0.5))
    $bmp.Save($icon.Path, [System.Drawing.Imaging.ImageFormat]::Png)
    $g.Dispose()
    $bmp.Dispose()
    Write-Host ("Created: " + $icon.Path)
}

# 生成 debug.keystore
$keytoolPath = Get-Command keytool -ErrorAction SilentlyContinue
if ($keytoolPath) {
    $ksDir = "$projectRoot\gradle"
    New-Item -ItemType Directory -Path $ksDir -Force | Out-Null
    $ksPath = "$ksDir\debug.keystore"
    if (-not (Test-Path $ksPath)) {
        & keytool -genkeypair -alias androiddebugkey -keypass android -keystore $ksPath -storepass android -dname "CN=Android Debug,O=Android,C=US" -validity 10000 -keyalg RSA -keysize 2048
        Write-Host "debug.keystore created"
    } else {
        Write-Host "debug.keystore already exists"
    }
} else {
    Write-Host "keytool not found, skipping keystore generation"
}

# 删除旧的手动构建文件（只删除已知旧文件）
$oldFiles = @(
    "$projectRoot\src\com\runsim\GpsSimulator.java",
    "$projectRoot\src\com\runsim\GpsSimulator.kt",
    "$projectRoot\src\com\runsim\MainActivity.java",
    "$projectRoot\src\com\runsim\MainActivity.kt",
    "$projectRoot\src\com\runsim\RunSimService.java",
    "$projectRoot\src\com\runsim\RunSimService.kt",
    "$projectRoot\src\com\runsim\StepSimulator.java",
    "$projectRoot\src\com\runsim\StepSimulator.kt",
    "$projectRoot\AndroidManifest.xml",
    "$projectRoot\RunSim.apk",
    "$projectRoot\Build-APK.ps1"
)
foreach ($f in $oldFiles) {
    if (Test-Path $f) {
        Remove-Item $f -Force
        Write-Host "Removed: $f"
    }
}

# 删除旧的 Kotlin 模块目录
$oldDirs = @(
    "$projectRoot\app\src\main\java\com\runsim\core",
    "$projectRoot\app\src\main\java\com\runsim\data",
    "$projectRoot\app\src\main\java\com\runsim\sim",
    "$projectRoot\app\src\main\java\com\runsim\ui",
    "$projectRoot\app\src\main\java\com\runsim\util",
    "$projectRoot\build"
)
foreach ($d in $oldDirs) {
    if (Test-Path $d) {
        Remove-Item $d -Recurse -Force
        Write-Host "Removed dir: $d"
    }
}

Write-Host ""
Write-Host "=== DONE ==="

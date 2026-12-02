# 构建 Windows 可执行包（需在 Windows 上执行）
# 输出：dist\app-windows\DBOps\DBOps.exe（便携版，自带 JRE）
# 若安装了 WiX Toolset 3，再生成 dist\app-windows\DBOps-1.0.msi
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

$AppName = "DBOps"
$AppVersion = "1.0"
$Jar = "db-project-1.0-SNAPSHOT.jar"
$MainClass = "com.sunzh.launcher.AppLauncher"
$Dist = "dist\app-windows"

if (-not (Get-Command jpackage -ErrorAction SilentlyContinue)) {
    throw "缺少 jpackage，请安装 JDK 21+"
}

Write-Host "[1/3] 构建 fat jar"
mvn -q -DskipTests clean package

Write-Host "[2/3] 打包 app-image（自带 JRE）"
$Input = "target\jpackage-input"
Remove-Item -Recurse -Force $Input, $Dist -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Path $Input, $Dist | Out-Null
Copy-Item "target\$Jar" $Input

# 有 ImageMagick 时生成 .ico；没有则用 Java 默认图标
$IconArgs = @()
if (Get-Command magick -ErrorAction SilentlyContinue) {
    $Ico = "dist\DBOps.ico"
    magick -background none "src\main\resources\icons\app-icon.svg" -define icon:auto-resize=256,128,64,48,32,16 $Ico
    if (Test-Path $Ico) { $IconArgs = @("--icon", (Resolve-Path $Ico)) }
}

jpackage --type app-image `
    --name $AppName --app-version $AppVersion `
    --input $Input --main-jar $Jar --main-class $MainClass `
    --java-options "-Dfile.encoding=UTF-8" `
    @IconArgs --dest $Dist

# 配置目录放在 jar 同级；把当前项目的 conf\ 一起打进包（注意：包内会包含数据库密码）
New-Item -ItemType Directory -Force "$Dist\$AppName\conf" | Out-Null
if (Test-Path "conf") {
    Copy-Item -Recurse -Force "conf\*" "$Dist\$AppName\conf\"
    Write-Host "已打包当前 conf\（含数据源配置）"
}

Write-Host "[3/3] 生成 MSI（仅在安装 WiX Toolset 3 时）"
if ((Get-Command candle -ErrorAction SilentlyContinue) -and (Get-Command light -ErrorAction SilentlyContinue)) {
    jpackage --type msi `
        --name $AppName --app-version $AppVersion `
        --app-image (Resolve-Path "$Dist\$AppName") `
        --dest $Dist @IconArgs
    Write-Host "  $Dist\$AppName-$AppVersion.msi"
} else {
    Write-Host "  跳过 MSI：未检测到 WiX Toolset 3（便携版已生成）"
}

Write-Host "完成：$Dist\$AppName\$AppName.exe"

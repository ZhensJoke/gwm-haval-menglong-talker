$ErrorActionPreference = "Stop"

$Jdk = "C:\jdk17\out\jdk-17.0.13+11"
$Sdk = "C:\android-sdk"
$BuildTools = Join-Path $Sdk "build-tools\28.0.3"
$AndroidJar = Join-Path $Sdk "platforms\android-28\android.jar"

$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$AsciiRoot = "C:\talker-src"
$OutDir = Join-Path $Root "out"

if (-not (Test-Path (Join-Path $Jdk "bin\javac.exe"))) { throw "找不到 JDK 17：$Jdk" }
if (-not (Test-Path $AndroidJar)) { throw "找不到 android.jar：$AndroidJar" }

if (Test-Path $AsciiRoot) { Remove-Item $AsciiRoot -Recurse -Force }
New-Item -ItemType Directory -Force -Path $AsciiRoot | Out-Null
Copy-Item (Join-Path $Root "app") (Join-Path $AsciiRoot "app") -Recurse -Force

$App = Join-Path $AsciiRoot "app\src\main"
$Gen = Join-Path $AsciiRoot "gen"
$Obj = Join-Path $AsciiRoot "obj"
$Dex = Join-Path $AsciiRoot "dex"
New-Item -ItemType Directory -Force -Path $Gen, $Obj, $Dex, $OutDir | Out-Null

$env:JAVA_HOME = $Jdk
$env:Path = "$Jdk\bin;$BuildTools;" + $env:Path

Write-Host "1/6 编译资源"
& aapt.exe package -f -m -J $Gen -M (Join-Path $App "AndroidManifest.xml") -S (Join-Path $App "res") -A (Join-Path $App "assets") -I $AndroidJar
if ($LASTEXITCODE -ne 0) { throw "aapt 资源编译失败" }

Write-Host "2/6 编译 Java"
$sources = @()
$sources += Get-ChildItem (Join-Path $App "java") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
$sources += Get-ChildItem $Gen -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& javac.exe -encoding UTF-8 -source 1.8 -target 1.8 -classpath $AndroidJar -d $Obj $sources
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "3/6 生成 dex"
$classFiles = @(Get-ChildItem $Obj -Recurse -Filter *.class | ForEach-Object { $_.FullName })
& "$Jdk\bin\java.exe" -cp (Join-Path $BuildTools "lib\d8.jar") com.android.tools.r8.D8 --lib $AndroidJar --output $Dex $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }
if (-not (Test-Path (Join-Path $Dex "classes.dex"))) { throw "未生成 classes.dex" }

Write-Host "4/6 打包 APK"
$unsigned = Join-Path $AsciiRoot "unsigned.apk"
& aapt.exe package -f -M (Join-Path $App "AndroidManifest.xml") -S (Join-Path $App "res") -A (Join-Path $App "assets") -I $AndroidJar -F $unsigned
if ($LASTEXITCODE -ne 0) { throw "aapt 打包失败" }
Push-Location $Dex
& aapt.exe add -f $unsigned classes.dex
if ($LASTEXITCODE -ne 0) { Pop-Location; throw "写入 classes.dex 失败" }
Pop-Location

Write-Host "5/6 对齐并签名"
$aligned = Join-Path $AsciiRoot "aligned.apk"
& zipalign.exe -f 4 $unsigned $aligned
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

$ksDir = "C:\talker-sign"
New-Item -ItemType Directory -Force -Path $ksDir | Out-Null
$ks = Join-Path $ksDir "talker.keystore"
if (-not (Test-Path $ks)) {
    & keytool.exe -genkeypair -keystore $ks -alias talker -keyalg RSA -keysize 2048 -validity 10000 -storepass talker123 -keypass talker123 -dname "CN=Talker, OU=Dev, O=Talker, C=CN"
}
$signedAscii = "C:\talker-src\talker-signed.apk"
$signerJar = Join-Path $BuildTools "lib\apksigner.jar"
& "$Jdk\bin\java.exe" -jar $signerJar sign --ks $ks --ks-pass pass:talker123 --key-pass pass:talker123 --out $signedAscii $aligned
if ($LASTEXITCODE -ne 0) { throw "签名失败" }
& "$Jdk\bin\java.exe" -jar $signerJar verify $signedAscii
if ($LASTEXITCODE -ne 0) { throw "签名校验失败" }
if (-not (Test-Path $signedAscii)) { throw "签名后未生成 APK" }

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null
$finalName = "talker-3.14.1.apk"
Copy-Item $signedAscii (Join-Path $OutDir $finalName) -Force
Copy-Item $signedAscii (Join-Path $Root $finalName) -Force
Copy-Item $signedAscii "C:\Users\zhens\Desktop\车机\喊话器-3.14.1.apk" -Force
Write-Host "完成：C:\Users\zhens\Desktop\车机\喊话器-3.14.1.apk"

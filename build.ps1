param(
    [string]$BuildDir = (Join-Path $PSScriptRoot "build"),
    [string]$OutApk = (Join-Path $PSScriptRoot "wifi7-mlo-fix.apk"),
    [string]$Keystore = (Join-Path $PSScriptRoot "thor-wifi7-fix.jks")
)
$ErrorActionPreference = "Stop"

$Root = $PSScriptRoot
$SdkRoot = Join-Path $env:LOCALAPPDATA "Android\Sdk"
$BuildTools = Join-Path $SdkRoot "build-tools\35.0.0"
$AndroidJar = Join-Path $SdkRoot "platforms\android-35\android.jar"

$Aapt2 = Join-Path $BuildTools "aapt2.exe"
$D8 = Join-Path $BuildTools "d8.bat"
$ZipAlign = Join-Path $BuildTools "zipalign.exe"
$ApkSigner = Join-Path $BuildTools "apksigner.bat"

if (Test-Path $BuildDir) { Remove-Item -Recurse -Force $BuildDir }
New-Item -ItemType Directory -Force -Path `
    (Join-Path $BuildDir "test-classes"), `
    (Join-Path $BuildDir "stubs-classes"), `
    (Join-Path $BuildDir "main-classes"), `
    (Join-Path $BuildDir "dex"), `
    (Join-Path $BuildDir "res-flat") | Out-Null

Write-Host "=== 1. Compiling & running JVM unit tests ==="
& javac --release 11 -d (Join-Path $BuildDir "test-classes") `
    (Join-Path $Root "src\main\java\com\thor\wifi7mlofix\MultiLinkParser.java") `
    (Join-Path $Root "src\test\java\com\thor\wifi7mlofix\MultiLinkParserTest.java")
if ($LASTEXITCODE -ne 0) { throw "Unit test compilation failed" }

& java -cp (Join-Path $BuildDir "test-classes") com.thor.wifi7mlofix.MultiLinkParserTest
if ($LASTEXITCODE -ne 0) { throw "Unit tests failed" }

Write-Host "=== 2. Compiling compile-only Xposed stubs ==="
$StubFiles = Get-ChildItem -Recurse -Filter "*.java" (Join-Path $Root "stubs") | ForEach-Object { $_.FullName }
& javac --release 11 -d (Join-Path $BuildDir "stubs-classes") @StubFiles
if ($LASTEXITCODE -ne 0) { throw "Stub compilation failed" }

Write-Host "=== 3. Compiling module classes ==="
$MainFiles = Get-ChildItem -Recurse -Filter "*.java" (Join-Path $Root "src\main\java") | ForEach-Object { $_.FullName }
$Classpath = "$AndroidJar;$(Join-Path $BuildDir 'stubs-classes')"
& javac --release 11 -cp $Classpath -d (Join-Path $BuildDir "main-classes") @MainFiles
if ($LASTEXITCODE -ne 0) { throw "Module compilation failed" }

Write-Host "=== 4. Running d8 (producing classes.dex without stubs) ==="
$ClassFiles = Get-ChildItem -Recurse -Filter "*.class" (Join-Path $BuildDir "main-classes") | ForEach-Object { $_.FullName }
& $D8 --release --min-api 33 --lib $AndroidJar --classpath (Join-Path $BuildDir "stubs-classes") `
    --output (Join-Path $BuildDir "dex") @ClassFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "=== 5. Packaging resources & manifest with aapt2 ==="
$ResZip = Join-Path $BuildDir "res-flat\res.zip"
& $Aapt2 compile --dir (Join-Path $Root "src\main\res") -o $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

$UnsignedApk = Join-Path $BuildDir "unsigned.apk"
& $Aapt2 link -I $AndroidJar `
    --manifest (Join-Path $Root "src\main\AndroidManifest.xml") `
    -A (Join-Path $Root "src\main\assets") `
    -o $UnsignedApk $ResZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "=== 6. Adding classes.dex into APK ==="
$DexFile = Join-Path $BuildDir "dex\classes.dex"
python -c "
import zipfile, sys
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, 'a', compression=zipfile.ZIP_STORED) as z:
    z.write(dex, 'classes.dex')
" $UnsignedApk $DexFile
if ($LASTEXITCODE -ne 0) { throw "Failed adding classes.dex" }

Write-Host "=== 7. Aligning & signing APK ==="
$AlignedApk = Join-Path $BuildDir "aligned.apk"
& $ZipAlign -p -f 4 $UnsignedApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

if (-not (Test-Path $Keystore)) {
    & keytool -genkeypair -v -keystore $Keystore -alias thorwifi7 `
        -keyalg RSA -keysize 2048 -validity 10000 `
        -storepass thorwifi7fix -keypass thorwifi7fix `
        -dname "CN=ThorWifi7MloFix,O=Local,C=US"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

$FinalApk = $OutApk
& $ApkSigner sign --ks $Keystore --ks-key-alias thorwifi7 `
    --ks-pass pass:thorwifi7fix --key-pass pass:thorwifi7fix `
    --out $FinalApk $AlignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner sign failed" }

& $ApkSigner verify --verbose $FinalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Write-Host "=== DONE: $FinalApk ==="

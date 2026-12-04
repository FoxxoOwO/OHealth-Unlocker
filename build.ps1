$ErrorActionPreference = 'Stop'
$ROOT = $PSScriptRoot
$SDK = if ($env:ANDROID_SDK) { $env:ANDROID_SDK } else { 'D:\Android\SDK' }
$BT = Join-Path $SDK 'build-tools\34.0.0'
$AJ = Join-Path $SDK 'platforms\android-34\android.jar'
$BUILD = Join-Path $ROOT 'build'
$OUT = Join-Path $ROOT 'OHealthUnlocker-v1.1.apk'

$jdk17Bin = $env:JDK17_BIN
if (-not $jdk17Bin) {
    $jdk17Dir = Get-ChildItem 'C:\Program Files\Eclipse Adoptium\jdk-17*' -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if ($jdk17Dir) { $jdk17Bin = Join-Path $jdk17Dir.FullName 'bin' }
}
$JAVAC = if ($jdk17Bin -and (Test-Path (Join-Path $jdk17Bin 'javac.exe'))) { Join-Path $jdk17Bin 'javac.exe' } else { 'javac' }
$JAR = if ($jdk17Bin -and (Test-Path (Join-Path $jdk17Bin 'jar.exe'))) { Join-Path $jdk17Bin 'jar.exe' } else { 'jar' }
$JAVA = if ($jdk17Bin -and (Test-Path (Join-Path $jdk17Bin 'java.exe'))) { Join-Path $jdk17Bin 'java.exe' } else { 'java' }
$KEYTOOL = if ($jdk17Bin -and (Test-Path (Join-Path $jdk17Bin 'keytool.exe'))) { Join-Path $jdk17Bin 'keytool.exe' } else { 'keytool' }

if (-not (Test-Path $AJ)) { throw "Missing android.jar: $AJ" }
if (-not (Test-Path "$BT\aapt.exe")) { throw "Missing aapt.exe in $BT" }

if (Test-Path $BUILD) { Remove-Item -Recurse -Force $BUILD }
New-Item -ItemType Directory -Force -Path "$BUILD\apistub", "$BUILD\obj", "$BUILD\dex", "$BUILD\unsigned" | Out-Null

# 1. api stub
$apiSources = Get-ChildItem -Recurse (Join-Path $ROOT 'apistub') -Filter *.java | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\api_sources.txt", $apiSources)
$ErrorActionPreference = 'Continue'
& $JAVAC -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -d "$BUILD\apistub" "@$BUILD\api_sources.txt" > "$BUILD\log1.txt" 2>&1
Write-Output "1 apistub=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log1.txt"; exit 1 }
& $JAR cf "$BUILD\apistub.jar" -C "$BUILD\apistub" .
if ($LASTEXITCODE -ne 0) { exit 1 }

# 2. module
$modSources = Get-ChildItem -Recurse (Join-Path $ROOT 'src') -Filter *.java | ForEach-Object { $_.FullName }
[System.IO.File]::WriteAllLines("$BUILD\module_sources.txt", $modSources)
& $JAVAC -encoding UTF-8 -source 8 -target 8 -bootclasspath $AJ -classpath "$BUILD\apistub.jar" -d "$BUILD\obj" -nowarn "@$BUILD\module_sources.txt" > "$BUILD\log2.txt" 2>&1
Write-Output "2 module=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log2.txt"; exit 1 }

# 3. dex
[System.IO.File]::WriteAllLines("$BUILD\dex_inputs.txt", (Get-ChildItem -Recurse "$BUILD\obj" -Filter *.class | ForEach-Object { $_.FullName }))
& $JAVA -cp "$BT\lib\d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib $AJ --output "$BUILD\dex" "@$BUILD\dex_inputs.txt" > "$BUILD\log3.txt" 2>&1
Write-Output "3 dex=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log3.txt"; exit 1 }

# 4. package
& "$BT\aapt.exe" package -f -M "$ROOT\AndroidManifest.xml" -S "$ROOT\res" -I $AJ -F "$BUILD\unsigned\base.apk" > "$BUILD\log4.txt" 2>&1
Write-Output "4 aapt=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log4.txt"; exit 1 }
Push-Location "$BUILD\dex"; & "$BT\aapt.exe" add "$BUILD\unsigned\base.apk" classes.dex > "$BUILD\log4_dex.txt" 2>&1; $rc = $LASTEXITCODE; Pop-Location
if ($rc -ne 0) { Get-Content "$BUILD\log4_dex.txt"; exit 1 }
Push-Location $ROOT; & "$BT\aapt.exe" add "$BUILD\unsigned\base.apk" META-INF/xposed/java_init.list META-INF/xposed/module.prop META-INF/xposed/scope.list > "$BUILD\log4_meta.txt" 2>&1; $rc = $LASTEXITCODE; Pop-Location
if ($rc -ne 0) { Get-Content "$BUILD\log4_meta.txt"; exit 1 }

# 5. align + sign
& "$BT\zipalign.exe" -f 4 "$BUILD\unsigned\base.apk" "$BUILD\unsigned\aligned.apk" > "$BUILD\log5.txt" 2>&1
Write-Output "5 zipalign=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log5.txt"; exit 1 }
$KS = Join-Path $ROOT 'debug.keystore'
if (-not (Test-Path $KS)) {
    & $KEYTOOL -genkeypair -keystore $KS -storepass android -keypass android -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -keysize 2048 -validity 10000 > "$BUILD\log_ks.txt" 2>&1
    if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log_ks.txt"; exit 1 }
}
if (Test-Path $OUT) { Remove-Item -Force $OUT }
& $JAVA -cp "$BT\lib\apksigner.jar" com.android.apksigner.ApkSignerTool sign --ks $KS --ks-pass pass:android --ks-key-alias androiddebugkey --out $OUT "$BUILD\unsigned\aligned.apk" > "$BUILD\log6.txt" 2>&1
Write-Output "6 sign=$LASTEXITCODE"
if ($LASTEXITCODE -ne 0) { Get-Content "$BUILD\log6.txt"; exit 1 }
$verifyOut = & $JAVA -cp "$BT\lib\apksigner.jar" com.android.apksigner.ApkSignerTool verify --print-certs $OUT 2>&1
if ($LASTEXITCODE -ne 0) { $verifyOut; exit 1 }
$verifyOut | Select-Object -First 2
Get-Item $OUT | Select-Object Name, Length

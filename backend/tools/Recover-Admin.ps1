param([string]$ProvisionEmail)
$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '..')
try {
    $report = 'target/surefire-reports/TEST-com.cargoshare.AuthenticationTests.xml'
    $cp = $null
    if (Test-Path $report) {
        $xml = [xml](Get-Content $report -Raw)
        $cp = ($xml.testsuite.properties.property | Where-Object name -eq 'java.class.path').value
    }
    if (!$cp -or ($cp.Split(';') | Where-Object { $_ -and !(Test-Path -LiteralPath $_) })) {
        $mvn = (Get-Command mvn.cmd -ErrorAction SilentlyContinue).Source
        if (!$mvn) {
            $mvn = "$env:USERPROFILE\Downloads\maven-mvnd-1.0.6-windows-amd64\maven-mvnd-1.0.6-windows-amd64\mvn\bin\mvn.cmd"
        }
        & $mvn "-Dmaven.repo.local=$env:USERPROFILE\.m2\repository" -q compile dependency:build-classpath '-Dmdep.outputFile=target/recovery-cp.txt'
        if ($LASTEXITCODE) { throw 'Maven build failed.' }
        $cp = 'target/classes;' + (Get-Content target/recovery-cp.txt -Raw).Trim()
    }
    $tool = if ($ProvisionEmail) { "ProvisionAdmin" } else { "RecoverAdmin" }
    javac -cp $cp -d target/recovery src/main/java/com/cargoshare/AuthController.java "tools/$tool.java"
    if ($LASTEXITCODE) { throw 'Recovery command compilation failed.' }
    $toolArgs = @()
    if ($ProvisionEmail) { $toolArgs += $ProvisionEmail }
    java -cp "target/recovery;$cp" "com.cargoshare.$tool" @toolArgs
    if ($LASTEXITCODE) { throw 'Recovery did not complete.' }
} finally {
    Pop-Location
}



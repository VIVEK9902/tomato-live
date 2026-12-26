# Starts the Tomato Live backend locally, loading variables from the root .env file
# without printing any secret values.
# Builds the executable JAR if missing (or when -Rebuild is passed) and runs it with a
# relative path so Unicode characters in ancestor directories (e.g. OneDrive localized folders)
# do not break forked JVM classpath arguments under spring-boot:run.
param(
    [string]$EnvFile = (Join-Path $PSScriptRoot "..\.env"),
    [switch]$Rebuild
)

$ErrorActionPreference = "Stop"

if (Test-Path $EnvFile) {
    Get-Content $EnvFile -Encoding UTF8 | ForEach-Object {
        $line = $_.Trim().TrimStart([char]0xFEFF)
        if ($line -eq "" -or $line.StartsWith("#")) {
            return
        }
        $idx = $line.IndexOf("=")
        if ($idx -gt 0) {
            $key = $line.Substring(0, $idx).Trim()
            $val = $line.Substring($idx + 1)
            [Environment]::SetEnvironmentVariable($key, $val, "Process")
        }
    }
    Write-Host "Loaded environment variables from $EnvFile"
} else {
    Write-Host "No .env file found at $EnvFile; using application.yml defaults."
}

$backendDir = Join-Path $PSScriptRoot "..\backend"
Push-Location $backendDir
try {
    $jarPath = "target\tomato-live-0.1.0-SNAPSHOT.jar"
    if ($Rebuild -or -not (Test-Path $jarPath)) {
        .\mvnw.cmd -B -DskipTests package
        if ($LASTEXITCODE -ne 0) {
            exit $LASTEXITCODE
        }
    }
    java -jar $jarPath
} finally {
    Pop-Location
}

$ErrorActionPreference = "Stop"
Set-Location (Join-Path $PSScriptRoot "..\backend")
$env:MAVEN_OPTS = "-Xmx512m"
.\mvnw.cmd spring-boot:run "-Dspring-boot.run.jvmArguments=-Xmx512m"

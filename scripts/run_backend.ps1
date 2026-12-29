# 启动 DeviceQA-Lab Spring Boot 后端（默认监听 http://127.0.0.1:18088）
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')

$projectRoot = Split-Path -Parent $PSScriptRoot
$mvn = Join-Path $env:MAVEN_HOME 'bin\mvn.cmd'
$settings = Join-Path $projectRoot 'backend\maven-settings.xml'
$pom = Join-Path $projectRoot 'backend\pom.xml'

& $mvn -B -s $settings -f $pom spring-boot:run

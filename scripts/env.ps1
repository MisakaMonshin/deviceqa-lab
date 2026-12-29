# DeviceQA-Lab 环境变量加载脚本（复用 D:\DevTools，绝不打印密码）
$ErrorActionPreference = 'Stop'

$env:JAVA_HOME = 'D:\DevTools\Java\jdk-21.0.13.1+2'
$env:MAVEN_HOME = 'D:\DevTools\Maven\apache-maven-3.9.16'
$env:MYSQL_HOME = 'D:\DevTools\MySQL\mysql-8.4.13.1-winx64'
$env:OLLAMA_HOME = 'D:\DevTools\Ollama'
$env:OLLAMA_MODELS = 'D:\DevTools\OllamaModels'
$env:OLLAMA_HOST = '127.0.0.1:11434'
$env:NO_PROXY = '127.0.0.1,localhost'
$env:no_proxy = '127.0.0.1,localhost'

$env:Path = "$env:JAVA_HOME\bin;$env:MAVEN_HOME\bin;$env:MYSQL_HOME\bin;$env:Path"
if (Test-Path -LiteralPath $env:OLLAMA_HOME) {
    $env:Path = "$env:Path;$env:OLLAMA_HOME"
}

$projectRoot = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $projectRoot '.env.local'
if (Test-Path -LiteralPath $envFile) {
    [System.IO.File]::ReadAllLines($envFile, [System.Text.Encoding]::UTF8) | ForEach-Object {
        $line = $_.TrimStart([char]0xFEFF).Trim()
        if ($line -and -not $line.StartsWith('#') -and $line.Contains('=')) {
            $idx = $line.IndexOf('=')
            $k = $line.Substring(0, $idx).Trim()
            $v = $line.Substring($idx + 1).Trim()
            [Environment]::SetEnvironmentVariable($k, $v, 'Process')
        }
    }
}

param([string]$OutputPath = "$PSScriptRoot/../tmp/android-model-benchmark")
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.Speech
$fixtures = Get-Content -Raw -Encoding UTF8 -LiteralPath "$PSScriptRoot/../data/references/android-control-dialogues.json" |
    ConvertFrom-Json
$output = New-Item -Path $OutputPath -ItemType Directory -Force
$synth = New-Object System.Speech.Synthesis.SpeechSynthesizer
try {
    $russian = @($synth.GetInstalledVoices() | Where-Object { $_.Enabled -and $_.VoiceInfo.Culture.Name -eq 'ru-RU' })
    if (!$russian.Count) { throw 'Install a Russian Windows speech synthesis voice first.' }
    $doctor = $russian | Where-Object { $_.VoiceInfo.Gender -eq 'Male' } | Select-Object -First 1
    $patient = $russian | Where-Object { $_.VoiceInfo.Gender -eq 'Female' } | Select-Object -First 1
    if (!$doctor) { $doctor = $russian[0] }
    if (!$patient) { $patient = $russian[0] }
    Write-Output "Voices: $($doctor.VoiceInfo.Name) / $($patient.VoiceInfo.Name)"
    $format = New-Object System.Speech.AudioFormat.SpeechAudioFormatInfo(16000,
        [System.Speech.AudioFormat.AudioBitsPerSample]::Sixteen, [System.Speech.AudioFormat.AudioChannel]::Mono)
    $culture = [Globalization.CultureInfo]::GetCultureInfo('ru-RU')
    $utf8 = [System.Text.UTF8Encoding]::new($false)
    foreach ($fixture in $fixtures.PSObject.Properties) {
        $id = $fixture.Name
        $prompt = [System.Speech.Synthesis.PromptBuilder]::new($culture)
        $synth.Rate = if ($id -eq 'boundary') { -3 } else { -2 }
        $lines = @()
        foreach ($turn in $fixture.Value.turns) {
            $voice = if ($turn[0] -eq 'doctor') { $doctor } else { $patient }
            $prompt.StartVoice($voice.VoiceInfo.Name)
            $prompt.AppendText($turn[1])
            $prompt.EndVoice()
            $prompt.AppendBreak([TimeSpan]::FromMilliseconds(320))
            $lines += $turn[1]
        }
        $synth.SetOutputToWaveFile((Join-Path $output.FullName "$id.wav"), $format)
        $synth.Speak($prompt)
        $synth.SetOutputToNull()
        [IO.File]::WriteAllText((Join-Path $output.FullName "$id-verified.txt"), ($lines -join "`n"), $utf8)
        Write-Output "$id WAV and verified text"
    }
} finally {
    $synth.Dispose()
}

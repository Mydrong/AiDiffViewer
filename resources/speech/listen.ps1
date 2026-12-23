# Prints what is said: "~words so far", then "=finished phrase". Ends with Rider. -Wav listens to a recording, for tests.
param([int]$RiderPid, [string]$Wav)
$ErrorActionPreference = 'Stop'
[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false
try {
  Add-Type -AssemblyName System.Speech
  $engine = New-Object System.Speech.Recognition.SpeechRecognitionEngine
  $engine.LoadGrammar((New-Object System.Speech.Recognition.DictationGrammar))
  if ($Wav) { $engine.SetInputToWaveFile($Wav) } else { $engine.SetInputToDefaultAudioDevice() }
  $engine.EndSilenceTimeout = [TimeSpan]::FromMilliseconds(700)
  foreach ($name in 'SpeechHypothesized', 'SpeechRecognized', 'SpeechRecognitionRejected', 'RecognizeCompleted') {
    Register-ObjectEvent $engine $name -SourceIdentifier $name
  }
  $engine.RecognizeAsync([System.Speech.Recognition.RecognizeMode]::Multiple)
} catch {
  [Console]::Out.WriteLine('!' + $_.Exception.GetBaseException().Message)
  exit 1
}
[Console]::Out.WriteLine('?')
while ($true) {
  $next = Wait-Event -Timeout 1
  if ($next) {
    Remove-Event -EventIdentifier $next.EventIdentifier
    switch ($next.SourceIdentifier) {
      'SpeechHypothesized' { [Console]::Out.WriteLine('~' + $next.SourceEventArgs.Result.Text) }
      'SpeechRecognized' { [Console]::Out.WriteLine('=' + $next.SourceEventArgs.Result.Text) }
      'SpeechRecognitionRejected' { [Console]::Out.WriteLine('=') }
      'RecognizeCompleted' { exit 0 }
    }
  } elseif ($RiderPid -and -not (Get-Process -Id $RiderPid -ErrorAction SilentlyContinue)) { exit 0 }
}

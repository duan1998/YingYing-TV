# Fixed, noninteractive Windows OCR helper. JPEGs never leave memory.
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
[Console]::InputEncoding = [Console]::OutputEncoding = [Text.UTF8Encoding]::new($false)
Add-Type -AssemblyName System.Runtime.WindowsRuntime
Add-Type -AssemblyName System.Drawing
$null = [Windows.Media.Ocr.OcrEngine,Windows.Foundation,ContentType=WindowsRuntime]
$null = [Windows.Globalization.Language,Windows.Foundation,ContentType=WindowsRuntime]
$null = [Windows.Storage.Streams.InMemoryRandomAccessStream,Windows.Storage.Streams,ContentType=WindowsRuntime]
$null = [Windows.Graphics.Imaging.BitmapDecoder,Windows.Graphics,ContentType=WindowsRuntime]
$null = [Windows.Graphics.Imaging.SoftwareBitmap,Windows.Graphics,ContentType=WindowsRuntime]
$null = [Windows.Media.Ocr.OcrResult,Windows.Foundation,ContentType=WindowsRuntime]
$awaiter = [System.WindowsRuntimeSystemExtensions].GetMethods() | Where-Object {
    $_.Name -eq 'AsTask' -and $_.IsGenericMethod -and $_.GetParameters().Count -eq 1 -and
    $_.GetParameters()[0].ParameterType.Name -eq 'IAsyncOperation' + [char]96 + '1'
} | Select-Object -First 1
function Read-WinResult($Operation, [type]$Type) {
    $awaiter.MakeGenericMethod($Type).Invoke($null, @($Operation)).GetAwaiter().GetResult()
}
$language = [Windows.Media.Ocr.OcrEngine]::AvailableRecognizerLanguages | Where-Object { $_.LanguageTag -match '^zh-(Hans|CN)' } | Select-Object -First 1
if (!$language) { exit 42 }
$engine = [Windows.Media.Ocr.OcrEngine]::TryCreateFromLanguage($language)
if (!$engine) { exit 42 }
function Read-Frame([byte[]]$Bytes) {
    $memory = [IO.MemoryStream]::new($Bytes,$false)
    $picture = $screen = $graphics = $random = $outStream = $bitmap = $null
    try {
        $picture = [Drawing.Image]::FromStream($memory)
        $scale = [Math]::Min(3.0, 1810.0 / $picture.Width)
        $width = [int]($picture.Width*$scale)
        $height = [int]($picture.Height*$scale)
        $screen = [Drawing.Bitmap]::new($width,$height,[Drawing.Imaging.PixelFormat]::Format32bppArgb)
        $graphics = [Drawing.Graphics]::FromImage($screen)
        $graphics.InterpolationMode = [Drawing.Drawing2D.InterpolationMode]::HighQualityBicubic
        $graphics.DrawImage($picture,0,0,$width,$height)
        $random = [Windows.Storage.Streams.InMemoryRandomAccessStream]::new()
        $outStream = [IO.WindowsRuntimeStreamExtensions]::AsStreamForWrite($random)
        $screen.Save($outStream,[Drawing.Imaging.ImageFormat]::Bmp)
        $outStream.Flush()
        $random.Seek(0)
        $decoder = Read-WinResult ([Windows.Graphics.Imaging.BitmapDecoder]::CreateAsync($random)) ([Windows.Graphics.Imaging.BitmapDecoder])
        $bitmap = Read-WinResult ($decoder.GetSoftwareBitmapAsync()) ([Windows.Graphics.Imaging.SoftwareBitmap])
        $words = Read-WinResult ($engine.RecognizeAsync($bitmap)) ([Windows.Media.Ocr.OcrResult])
        $lines = @()
        foreach ($line in $words.Lines) {
            $x = $width; $y = $height; $r = 0; $b = 0
            foreach ($word in $line.Words) {
                $bounds = $word.BoundingRect
                $x = [Math]::Min([double]$x,$bounds.X)
                $y = [Math]::Min([double]$y,$bounds.Y)
                $r = [Math]::Max([double]$r,$bounds.X+$bounds.Width)
                $b = [Math]::Max([double]$b,$bounds.Y+$bounds.Height)
            }
            if ($x -lt $r -and $y -lt $b -and $line.Text.Length -lt 240) {
                $lines += @{text=$line.Text;cx=($x+$r)/2/$width;cy=($y+$b)/2/$height;w=($r-$x)/$width;h=($b-$y)/$height}
            }
        }
        @{lines=$lines}
    } finally {
        foreach ($obj in $bitmap,$outStream,$random,$graphics,$screen,$picture,$memory) { if ($obj) { $obj.Dispose() } }
    }
}
while ($null -ne ($line = [Console]::ReadLine())) {
    try {
        $frame = Read-Frame ([Convert]::FromBase64String($line))
        [Console]::WriteLine((ConvertTo-Json -InputObject $frame -Compress -Depth 5))
    } catch {
        [Console]::WriteLine('{"failed":true}')
    }
}

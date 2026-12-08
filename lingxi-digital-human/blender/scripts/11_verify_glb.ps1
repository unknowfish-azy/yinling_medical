# 解析 GLB 的 JSON chunk，校验材质 / 形态键 / 动画通道
param([string]$Path = "e:\ICT\Medical\lingxi-digital-human\blender\working\export\DH_ElderFemale.glb")

$fs = [System.IO.File]::OpenRead($Path)
try {
    $hdr = New-Object byte[] 12
    [void]$fs.Read($hdr, 0, 12)
    $lenBytes = New-Object byte[] 4
    [void]$fs.Read($lenBytes, 0, 4)
    $jsonLen = [BitConverter]::ToInt32($lenBytes, 0)
    $typeBytes = New-Object byte[] 4
    [void]$fs.Read($typeBytes, 0, 4)   # 'JSON'
    $jsonBytes = New-Object byte[] $jsonLen
    [void]$fs.Read($jsonBytes, 0, $jsonLen)
} finally { $fs.Close() }

$j = [Text.Encoding]::UTF8.GetString($jsonBytes) | ConvertFrom-Json

"materials = $($j.materials.Count)"
$j.materials | ForEach-Object { "  - $($_.name) pbr=[$($_.pbrMetallicRoughness.baseColorFactor -join ',')] rough=$($_.pbrMetallicRoughness.roughnessFactor) metal=$($_.pbrMetallicRoughness.metallicFactor)" }

"meshes = $($j.meshes.Count)"
foreach ($m in $j.meshes) {
  "  mesh $($m.name): primitives=$($m.primitives.Count) targetNames=$(($m.extras.targetNames) -join ',')"
  for ($i = 0; $i -lt $m.primitives.Count; $i++) {
    $p = $m.primitives[$i]
    "    prim[$i] mat=$($p.material) targets=$(($p.targets).Count) attrs=$(($p.attributes.PSObject.Properties.Name) -join '+')"
  }
}

"animations = $($j.animations.Count)"
foreach ($a in $j.animations) {
  $paths = @()
  foreach ($ch in $a.channels) {
    $t = $ch.target
    $paths += ("{0}/{1}.{2}" -f $t.node, $t.path, $(if ($t.extensions -and $t.extensions.KHR_animation_pointer) { ($t.extensions.KHR_animation_pointer.pointer) } else { '' }))
  }
  "  clip $($a.name): channels=$($a.channels.Count)"
  $paths | ForEach-Object { "      $_" }
}

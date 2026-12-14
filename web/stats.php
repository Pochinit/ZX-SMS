<?php
// ZX-SMS: счётчики сайта. Без баз данных, без IP-адресов — только числа в stats.json рядом.
//   stats.php          → JSON со счётчиками
//   stats.php?hit=1    → +1 просмотр; +1 посетитель, если у браузера ещё нет метки (cookie на год)
//   stats.php?dl=apk   → +1 скачивание и переход к файлу (apk | jar | jad)
header('Cache-Control: no-store');

$FILES = ['apk' => 'ZX-SMS.apk', 'jar' => 'ZX-SMS.jar', 'jad' => 'ZX-SMS.jad'];
$path = __DIR__ . '/stats.json';

function bump($path, $fn) {
    $f = fopen($path, 'c+');
    if (!$f) return null;
    flock($f, LOCK_EX);
    $s = json_decode(stream_get_contents($f), true);
    if (!is_array($s)) $s = [];
    $s += ['visitors' => 0, 'views' => 0, 'apk' => 0, 'jar' => 0, 'jad' => 0, 'since' => date('Y-m-d')];
    if ($fn) {
        $fn($s);
        ftruncate($f, 0);
        rewind($f);
        fwrite($f, json_encode($s));
        fflush($f);
    }
    flock($f, LOCK_UN);
    fclose($f);
    return $s;
}

if (isset($_GET['dl'])) {
    $k = $_GET['dl'];
    if (!isset($FILES[$k])) { http_response_code(404); exit; }
    bump($path, function (&$s) use ($k) { $s[$k]++; });
    header('Location: ' . $FILES[$k], true, 302);
    exit;
}

$fn = null;
if (isset($_GET['hit'])) {
    $isNew = empty($_COOKIE['zxv']);
    if ($isNew) setcookie('zxv', '1', ['expires' => time() + 365 * 86400, 'path' => '/', 'samesite' => 'Lax']);
    $fn = function (&$s) use ($isNew) { $s['views']++; if ($isNew) $s['visitors']++; };
}
$s = bump($path, $fn);
header('Content-Type: application/json; charset=utf-8');
echo json_encode($s ?: new stdClass());

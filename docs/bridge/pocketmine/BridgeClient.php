<?php
// PocketMine-MP (PMMP) 桥客户端：事件转发示例。
declare(strict_types=1);
final class BridgeClient {
    private static $socket = null;
    public static function start(string $host, int $port, string $token, string $serverName): void {
        self::$socket = @fsockopen($host, $port, $errno, $errstr, 5);
        if (!self::$socket) return;
        self::send(["type" => "hello", "token" => $token, "server" => $serverName]);
    }
    public static function chat(string $player, string $message): void {
        self::send(["type" => "chat", "player" => $player, "message" => $message]);
    }
    public static function join(string $player): void { self::send(["type" => "join", "player" => $player]); }
    public static function quit(string $player): void { self::send(["type" => "quit", "player" => $player]); }
    private static function send(array $data): void {
        if (!self::$socket) return;
        @fwrite(self::$socket, json_encode($data, JSON_UNESCAPED_UNICODE) . "\n");
    }
}

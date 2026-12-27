#!/usr/bin/env bash
set -euo pipefail
umask 077
export PATH="/usr/local/sbin:/usr/bin:/usr/sbin:/bin:/sbin:$PATH"

workspace=/mnt/workspace
project=$workspace/SCMU_taotao
runtime=$workspace/.taotao-runtime
state=$runtime/launch
env_file=$state/app.env
jar=$project/target/SCMU_taotao-0.0.1-SNAPSHOT.jar
mysql_socket=/run/mysqld/mysqld.sock
redis_config=/etc/redis/taotao.conf
app_pid_file=/run/taotao-dsw.pid
app_log=$state/app.log

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

wait_for() {
    local seconds=$1
    shift
    local deadline=$((SECONDS + seconds))
    until "$@"; do
        if (( SECONDS >= deadline )); then
            return 1
        fi
        sleep 1
    done
}

configure_app() {
    local db_password access_key secret_key pending
    read -r -s -p 'MySQL root 密码: ' db_password; printf '\n'
    read -r -s -p 'OSS AccessKey ID: ' access_key; printf '\n'
    read -r -s -p 'OSS AccessKey Secret: ' secret_key; printf '\n'
    [[ -n "$db_password" && -n "$access_key" && -n "$secret_key" ]] || fail '三项配置都不能为空。'

    pending=$(mktemp "$state/.app-env.XXXXXX")
    trap "rm -f -- '$pending'" EXIT
    printf 'export DB_PASSWORD=%q\nexport ALI_ACCESS_KEY=%q\nexport ALI_SECRET_KEY=%q\n' \
        "$db_password" "$access_key" "$secret_key" > "$pending"
    mv -f -- "$pending" "$env_file"
    trap - EXIT
    printf '凭据已保存在 %s（仅当前系统用户可读）。\n' "$env_file"
}

mysql_ready() {
    mysqladmin --protocol=socket --socket="$mysql_socket" --connect-timeout=2 ping >/dev/null 2>&1
}

redis_ready() {
    local reply
    reply=$(REDISCLI_AUTH="$redis_password" redis-cli -h 127.0.0.1 -p 6379 --raw PING 2>/dev/null)
    [[ "$reply" == PONG ]]
}

start_dependencies() {
    local command
    for command in mysqld mysqladmin redis-server redis-cli; do
        command -v "$command" >/dev/null || fail "系统层缺少 $command，请检查 DSW 是否重建了容器。"
    done
    [[ -d /var/lib/mysql/mysql ]] || fail '找不到已初始化的 MySQL 数据目录，请先从备份恢复。'
    [[ -r "$redis_config" ]] || fail "找不到 $redis_config，请检查 DSW 是否重建了容器。"
    [[ -d /var/lib/taotao-redis ]] || fail '找不到 Redis 数据目录，请先检查容器存储。'
    redis_password=$(awk '$1 == "requirepass" {print $2; exit}' "$redis_config")
    [[ -n "$redis_password" ]] || fail 'Redis 配置中缺少 requirepass。'

    if ! mysql_ready; then
        [[ -z "$(ss -H -ltn 'sport = :3306')" ]] || fail '3306 已有监听进程，但项目的 MySQL socket 未就绪。'
        install -d -o mysql -g mysql -m 0755 /run/mysqld
        mysqld --daemonize --user=mysql --bind-address=127.0.0.1 --port=3306 --mysqlx=OFF 9>&-
    fi
    wait_for 30 mysql_ready || fail 'MySQL 等待超时，请查看 /var/log/mysql/error.log。'
    printf '%s\n' 'MySQL 已启动。'

    if ! redis_ready; then
        [[ -z "$(ss -H -ltn 'sport = :6379')" ]] || fail '6379 已有监听进程，但 Redis 密码验证失败。'
        install -d -o redis -g redis -m 0750 /run/redis
        runuser -u redis -- redis-server "$redis_config" 9>&-
    fi
    wait_for 30 redis_ready || fail 'Redis 等待超时，请查看 /var/log/redis/taotao.log。'
    printf '%s\n' 'Redis 密码验证通过。'
}

check_database() (
    local client_file password table_count
    client_file=$(mktemp /run/taotao-mysql-client.XXXXXX)
    trap 'rm -f -- "$client_file"' EXIT
    password=${DB_PASSWORD//\\/\\\\}
    password=${password//\"/\\\"}
    printf '[client]\npassword="%s"\n' "$password" > "$client_file"
    table_count=$(mysql --defaults-file="$client_file" --protocol=TCP -h 127.0.0.1 -P 3306 -u root \
        --ssl-mode=REQUIRED --connect-timeout=3 -Nse \
        "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema='taotao_db' AND table_type='BASE TABLE';")
    [[ "$table_count" =~ ^[1-9][0-9]*$ ]] || fail 'taotao_db 里没有业务表，请先导入数据库。'
    printf 'MySQL TCP 验证通过，taotao_db 有 %s 张表。\n' "$table_count"
)

app_running() {
    [[ "$app_pid" =~ ^[1-9][0-9]*$ ]] && grep -Fzxq -- "$jar" "/proc/$app_pid/cmdline" 2>/dev/null
}

app_ready() {
    if ! app_running; then
        tail -n 25 "$app_log" >&2 || true
        fail "Java 进程已退出，日志：$app_log"
    fi
    ss -H -ltnp "sport = :$port" | grep -Fq "pid=$app_pid," &&
        curl --noproxy 127.0.0.1 -sS --max-time 2 -o /dev/null "$app_url" 2>/dev/null
}

start_app() {
    local app_pid='' app_url port
    [[ -r "$env_file" ]] || fail '请先运行本脚本并加 --configure 保存应用凭据。'
    # 该文件由 --configure 以 0600 权限生成。
    source "$env_file"
    check_database

    export JAVA_HOME="$runtime/temurin-25.0.5.1"
    export PATH="$JAVA_HOME/bin:$PATH"
    export SPRING_DATASOURCE_URL='jdbc:mysql://127.0.0.1:3306/taotao_db?sslMode=REQUIRED&serverTimezone=UTC'
    export SPRING_DATASOURCE_USERNAME=root
    export SPRING_DATA_REDIS_HOST=127.0.0.1 SPRING_DATA_REDIS_PORT=6379
    export REDIS_PASSWORD="$redis_password"
    export SERVER_PORT="${SERVER_PORT:-8080}"
    port=$SERVER_PORT
    [[ "$port" =~ ^[1-9][0-9]{0,4}$ ]] && (( port <= 65535 )) || fail 'SERVER_PORT 不是有效端口。'
    app_url="http://127.0.0.1:$port/"

    [[ -x "$JAVA_HOME/bin/java" ]] || fail "找不到 JDK：$JAVA_HOME"
    cd "$project"
    if [[ -r "$app_pid_file" ]]; then
        read -r app_pid < "$app_pid_file" || true
    fi
    if ! app_running; then
        [[ -z "$(ss -H -ltn "sport = :$port")" ]] || fail "应用端口 $port 已被其他进程监听。"
        if [[ ! -s "$jar" ]]; then
            sh ./mvnw -DskipTests package
        fi
        [[ -s "$jar" ]] || fail "没有找到构建产物：$jar"
        nohup "$JAVA_HOME/bin/java" -jar "$jar" </dev/null >> "$app_log" 2>&1 9>&- &
        app_pid=$!
        printf '%s\n' "$app_pid" > "$app_pid_file"
    fi

    if ! wait_for 90 app_ready; then
        tail -n 25 "$app_log" >&2 || true
        fail "应用 HTTP 检查未通过，日志：$app_log"
    fi
    printf '应用已启动，PID %s，监听端口 %s。日志：%s\n' "$app_pid" "$port" "$app_log"
}

if (( $# > 1 )); then
    fail '用法：bash taotao-start.sh [--configure | --dependencies-only]'
fi
case "${1:-}" in
    ''|--configure|--dependencies-only) ;;
    *) fail '用法：bash taotao-start.sh [--configure | --dependencies-only]' ;;
esac

(( EUID == 0 )) || fail '请在 DSW 的 root 终端中运行。'
install -d -m 0700 "$state"
exec 9>/run/lock/taotao-dsw.lock
flock -n 9 || fail '另一个启动或配置命令正在运行。'

if [[ "${1:-}" == --configure ]]; then
    configure_app
else
    start_dependencies
    if [[ "${1:-}" != --dependencies-only ]]; then
        start_app
    fi
fi

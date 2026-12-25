# Hermes Agent 部署到 Altare

> 状态: 部署准备, 尚未部署。等集成完成、父代理决定后再执行本文步骤。
> 原则: 真实 API key 只放在 Altare 服务器的 `.env` 里, 不进仓库、不进代码、不发聊天。

## 0. 前置

- 本地项目: `~/workspace/hermes-agent/`(含 `backend/app.py`、`frontend/`、`run.sh`、`.env.example`)
- Altare 入口脚本: `~/workspace/altare/ssh.sh`(已存在, 直接用, 不要把里面的连接信息抄进仓库)
- 服务器目标目录(约定): `~/hermes-agent/`
- 服务端口(约定): `8765`, 只监听本机, 对外走隧道域名, 不直接开公网端口
  - 若 8765 被占用, 改服务器 `.env` 里的 `PORT`, 并同步改隧道转发端口

## 1. 上传代码(scp / rsync)

优先 rsync 增量同步, 排除 `.env`、日志、venv、缓存:

```bash
cd ~/workspace/hermes-agent
# 先看 ssh.sh 怎么连的(只在本地看, 不外发), 确认 scp/rsync 的目标写法与之一致
# 下面 <altare> 代指 ssh.sh 里配置的主机别名/地址, 按实际替换

rsync -avz --delete \
  --exclude '.env' --exclude 'logs/' --exclude '.venv/' \
  --exclude '__pycache__/' --exclude '.hermes.pid' \
  ./ <altare>:~/hermes-agent/
```

没有 rsync 时用 scp:

```bash
scp -r backend frontend run.sh .env.example deploy-altare.md <altare>:~/hermes-agent/
# 注意: 绝不要 scp 本地的 .env(本地也不该有真实 key)
```

## 2. 登录服务器装依赖、填 key

```bash
~/workspace/altare/ssh.sh
# ---- 以下在 Altare 上执行 ----
cd ~/hermes-agent
python3 --version

# 有 requirements 就建 venv 装依赖; 纯标准库则跳过
if [ -f backend/requirements.txt ]; then
  python3 -m venv .venv
  .venv/bin/pip install -r backend/requirements.txt
fi

# 填 key: 只在这一步、只在服务器上
cp -n .env.example .env
chmod 600 .env
nano .env        # 填 LLM_API_KEY=..., 确认 PORT=8765
chmod +x run.sh
```

检查 `.gitignore` 至少包含(仓库里确认, 没有就补):

```
.env
logs/
.venv/
__pycache__/
.hermes.pid
```

## 3. 启动与本机验证

```bash
cd ~/hermes-agent
./run.sh            # nohup 后台启动, 日志 logs/hermes.log, pid 在 .hermes.pid
./run.sh status
curl -s http://127.0.0.1:8765/ | head
tail -n 50 logs/hermes.log
```

- 临时改端口/模型不用改文件: `PORT=9000 ./run.sh restart`(shell 变量优先于 `.env`)
- 停止/重启: `./run.sh stop` / `./run.sh restart`

## 4. 对外访问: 隧道域名

Altare 只有一个公网端口且已有 QQ 中继在用, **不要**为 Hermes 新开公网端口, 走现有 Cloudflare Quick Tunnel 路线:

1. 隧道把域名转发到本机 `http://127.0.0.1:8765`。
   - Quick Tunnel 的 URL 是临时的, 每次重启隧道都会变, 以服务器上隧道日志里打印的最新 URL 为准, 不要把旧 URL 写死进代码/文档。
   - 已有域名 `zhaofan.dpdns.org` 是命名隧道绑定的(当前未绑定, 需要绑卡, 用户已放弃)——不要擅自恢复命名隧道, 除非用户明确要求。
2. 验证: 浏览器打开隧道 URL, 能看到前端页面; 再发一条消息确认模型有回复(这一步会消耗一点 AMD 额度, 每天 5 点, 省着测)。
3. 前端调后端接口一律用相对路径(同域名), 不要写死 `127.0.0.1:8765`, 否则隧道访问时浏览器会去连用户自己的电脑。

## 5. 保活(systemd 优先, cron 兜底)

先确认 Altare 上能不能用 systemd user 服务:

```bash
systemctl --user status >/dev/null 2>&1 && echo systemd-user-ok || echo no-systemd-user
```

### 方案 A: systemd user 服务(能用就用这个)

`~/.config/systemd/user/hermes-agent.service`:

```ini
[Unit]
Description=Hermes Agent
After=network-online.target

[Service]
Type=simple
WorkingDirectory=%h/hermes-agent
EnvironmentFile=%h/hermes-agent/.env
ExecStart=/usr/bin/python3 %h/hermes-agent/backend/app.py
Restart=always
RestartSec=5

[Install]
WantedBy=default.target
```

```bash
# 用了 venv 就把 ExecStart 的 python3 换成 %h/hermes-agent/.venv/bin/python
systemctl --user daemon-reload
systemctl --user enable --now hermes-agent
loginctl enable-linger "$USER"   # 退出登录后也常驻(没权限就跳过, 靠方案 B)
systemctl --user status hermes-agent
journalctl --user -u hermes-agent -n 50 --no-pager
```

注意: 用 systemd 时不要再跑 `./run.sh`, 二选一, 避免端口冲突。

### 方案 B: cron 看门狗(无 systemd 时)

```bash
crontab -e
# 每分钟检查, 没在跑就拉起(run.sh 本身幂等, 在跑会直接退出)
* * * * * cd $HOME/hermes-agent && ./run.sh >> logs/watchdog.log 2>&1
# 开机自启
@reboot cd $HOME/hermes-agent && ./run.sh >> logs/watchdog.log 2>&1
```

Altare 空闲会休眠, 保活只能保证进程死了能拉起, 不能保证 24 小时秒回; 隧道 URL 也可能随休眠/重启变化, 访问不了先查隧道日志再查服务。

## 6. 更新发布

```bash
# 本地改完代码后重复第 1 步 rsync(仍然排除 .env), 然后在服务器上:
cd ~/hermes-agent
./run.sh restart        # 或 systemctl --user restart hermes-agent
tail -n 50 logs/hermes.log
curl -s http://127.0.0.1:8765/ | head
```

## 7. 故障排查速查

| 现象 | 先查 |
|---|---|
| 启动失败 | `tail -n 50 logs/hermes.log`, 多半是依赖没装或端口被占(`ss -tlnp \| grep 8765`) |
| 页面能开、模型不回 | `.env` 里 `LLM_API_KEY` 是否填了、AMD 当天 5 点额度是否用完; 额度没了按 `.env.example` 注释切 SenseNova |
| 隧道域名打不开 | 隧道进程是否在跑、URL 是否已变(看隧道日志最新一行); 本机 `curl 127.0.0.1:8765` 先分清是服务问题还是隧道问题 |
| 重启后没自启 | systemd 是否 enable + linger, 或 cron 两行是否还在(`crontab -l`) |

## 8. 安全红线

- 真实 key 只存在于服务器 `~/hermes-agent/.env`(权限 600); 仓库、代码、文档、聊天里一律不出现。
- 上传时永远排除 `.env`; 如果 key 曾经进过仓库或聊天, 立刻去平台重置, 不要只是删文件。
- 服务只监听本机 + 隧道转发, 不直接暴露公网端口; 页面若无登录, 隧道 URL 不要公开传播。

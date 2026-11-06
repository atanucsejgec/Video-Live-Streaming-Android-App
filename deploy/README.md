# Running the live streaming server

This folder runs the whole server with Docker: the video part (`media`), the
stream list and rules (`api`), and the web front door (`web`). Everything lives in
one Docker Compose project called `live-streaming`. Every command below only
touches that project. Other software on the VPS is not stopped or changed.

Run all commands from this `deploy` folder.

## What you need first

- A VPS with Docker and the Docker Compose plugin (`docker compose version` works).
- `git`.
- A private GitHub repository holding this code. Keep it private, because the
  project is not meant to be public. Use a deploy key or a personal access token
  to clone it.

## 1. Check the ports are free

The server needs port 8080 (web) and port 1935 (live video in). Run:

```
ss -ltn | grep -E ':(8080|1935) '
```

If this prints nothing, both ports are free. If it prints a line, something else
already uses that port. Pick other numbers in step 4 (`HTTP_PORT`, `RTMP_PORT`)
instead of stopping the other software.

## 2. Open the ports in the VPS firewall

Allow incoming TCP traffic on the two ports (8080 and 1935, or your replacements)
in your VPS provider's firewall panel, and in `ufw` if you use it:

```
sudo ufw allow 8080/tcp
sudo ufw allow 1935/tcp
```

No other port needs to be open.

## 3. Get the code

```
git clone <your private repository address> live-streaming
cd live-streaming/deploy
```

## 4. Fill in the settings

```
cp .env.example .env
nano .env
```

Replace `CHANGE_ME` in `PUBLIC_HTTP_URL` and `PUBLIC_RTMP_URL` with the public IP
address or domain name of the VPS, and change the port numbers there too if you
changed them above. Do not leave a value empty: an empty value does not fall back
to the default. Delete the line instead. The `.env` file is private and is never
committed to git.

## 5. Start it

```
docker compose up -d --build
```

The first build takes several minutes and uses up to 2 CPU cores, so other
software on the VPS may run slower for a few minutes. It is safe, and it ends on
its own.

## 6. Check it

```
bash check.sh
```

It prints `ALL GOOD` when everything works. If it prints `SOMETHING IS WRONG`,
copy everything it printed and send it back. This script only looks; it does not
change or stop anything.

## Updating

```
git pull
docker compose up -d --build
bash check.sh
```

Live streams running at that moment may drop for a short while when the video
part restarts. Phones reconnect on their own within a minute.

## Stopping

```
docker compose down
```

This stops only the `live-streaming` project. Do not add `-v`: that would also
delete the project's stored data.

## Do not run the test scripts on the VPS

The files in `deploy/test/` are for development machines. They delete the
project's containers and data when they finish. Never run them on the VPS.

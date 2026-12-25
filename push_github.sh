#!/data/data/com.termux/files/usr/bin/bash
set -e

REPO_NAME="${1:-game-turbo-shizuku}"

echo "=== Game Turbo -> Push ke Repo Baru GitHub ==="

if ! command -v git >/dev/null 2>&1; then
  echo "[!] git belum terinstal. Jalankan: pkg install git"
  exit 1
fi

git init -b main
if [ -z "$(git config user.name 2>/dev/null)" ]; then
  git config user.name "GameTurbo Builder"
fi
if [ -z "$(git config user.email 2>/dev/null)" ]; then
  git config user.email "builder@local.termux"
fi
git add .
if ! git diff --cached --quiet; then
  git commit -m "Initial release: Game Turbo v1.0.0 (Shizuku + Freeform Dock)"
fi

if command -v gh >/dev/null 2>&1; then
  echo "[*] Membuat repo baru '$REPO_NAME' lewat GitHub CLI (gh)..."
  gh repo create "$REPO_NAME" --public --source=. --remote=origin --push
  echo "[OK] Berhasil push! Cek tab Actions di GitHub untuk download GameTurbo-v1.0.0.apk"
else
  echo "[*] GitHub CLI (gh) tidak ditemukan."
  echo "    1. Buat repo kosong baru di https://github.com/new (nama: $REPO_NAME)"
  echo "    2. Masukkan URL repo (contoh: https://github.com/username/$REPO_NAME.git):"
  read -r REPO_URL
  if [ -z "$REPO_URL" ]; then
    echo "[!] URL kosong, dibatalkan."
    exit 1
  fi
  git remote remove origin 2>/dev/null || true
  git remote add origin "$REPO_URL"
  git push -u origin main
  echo "[OK] Berhasil push! Buka tab Actions di repo GitHub kamu untuk unduh GameTurbo-v1.0.0.apk"
fi

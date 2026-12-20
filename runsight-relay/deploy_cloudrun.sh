#!/usr/bin/env bash
set -euo pipefail

# 部署 runsight-relay 到 Cloud Run（台灣 asia-east1），預設沿用 FitRace Live 的 GCP 專案與帳單。
# 用法：
#   ./deploy_cloudrun.sh
#   GCP_PROJECT=other-project ./deploy_cloudrun.sh
#
# --max-instances 1：房間表在記憶體，Console 與手機必須落在同一個執行個體。
# --timeout 3600：Cloud Run 單一 WebSocket 最長 60 分鐘，到時兩端會自動重連（同房間碼）。

PROJECT="${GCP_PROJECT:-fitrace-live-tw}"
REGION="${GCP_REGION:-asia-east1}"
SERVICE="${RUNSIGHT_SERVICE:-runsight-relay}"

cd "$(dirname "$0")"
gcloud services enable run.googleapis.com cloudbuild.googleapis.com artifactregistry.googleapis.com --project="$PROJECT"
gcloud run deploy "$SERVICE" --source . \
  --project="$PROJECT" --region="$REGION" \
  --allow-unauthenticated \
  --min-instances=0 --max-instances=1 --concurrency=1000 \
  --cpu=1 --memory=256Mi --timeout=3600

URL="$(gcloud run services describe "$SERVICE" --project="$PROJECT" --region="$REGION" --format='value(status.url)')"
curl -fsS "${URL}/runsight/health"; echo
echo ">>> Live: ${URL}"
echo "    Console 編譯參數：-Prunsight.relayUrl=${URL/https:/wss:}/runsight/v1"

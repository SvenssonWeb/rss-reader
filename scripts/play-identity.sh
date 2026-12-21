#!/usr/bin/env bash
# Run once in Cloud Shell with a dedicated, existing, unbilled project.
set -euo pipefail
project=${1:?Pass the Google Cloud project ID}
number=$(gcloud projects describe "$project" --format='value(projectNumber)')
account="rss-internal@$project.iam.gserviceaccount.com"
pool="projects/$number/locations/global/workloadIdentityPools/rss-play"
gcloud services enable androidpublisher.googleapis.com iam.googleapis.com iamcredentials.googleapis.com sts.googleapis.com --project="$project"
gcloud iam service-accounts create rss-internal --project="$project"
gcloud iam workload-identity-pools create rss-play --location=global --project="$project" --display-name='RSS Play'
gcloud iam workload-identity-pools providers create-oidc github \
  --project="$project" --location=global --workload-identity-pool=rss-play \
  --issuer-uri=https://token.actions.githubusercontent.com \
  --attribute-mapping='google.subject=assertion.sub,attribute.repository_id=assertion.repository_id' \
  --attribute-condition="assertion.repository_id == '1503614797' && assertion.workflow_ref == 'SvenssonWeb/rss-reader/.github/workflows/android.yml@refs/heads/main' && assertion.event_name in ['workflow_dispatch','push'] && assertion.environment == 'play-internal'"
gcloud iam service-accounts add-iam-policy-binding "$account" --project="$project" \
  --role=roles/iam.workloadIdentityUser \
  --member="principalSet://iam.googleapis.com/$pool/attribute.repository_id/1503614797"
printf 'PLAY_PROVIDER=%s/providers/github\nPLAY_ACCOUNT=%s\n' "$pool" "$account"

#!/usr/bin/env bash
set -euo pipefail

export AWS_PROFILE="${AWS_PROFILE:-trip-coordinator-dev}"
export AWS_REGION=us-east-1
export AWS_DEFAULT_REGION=us-east-1

terraform_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/terraform/ecs-api"

echo "Starting the database..."
db_status() {
  aws rds describe-db-instances --db-instance-identifier trip-coordinator-dev-postgres --query 'DBInstances[0].DBInstanceStatus' --output text
}

# A database that is still stopping cannot be started yet, so let it finish first.
while [ "$(db_status)" = "stopping" ]; do
  echo "Database is still stopping, waiting..."
  sleep 20
done

if [ "$(db_status)" = "stopped" ]; then
  aws rds start-db-instance --db-instance-identifier trip-coordinator-dev-postgres > /dev/null
else
  echo "Database is already $(db_status)."
fi

echo "Waiting for the database to be available..."
aws rds wait db-instance-available --db-instance-identifier trip-coordinator-dev-postgres

echo "Scaling the API service up to 1..."
aws ecs update-service --cluster trip-coordinator-dev-api --service trip-coordinator-dev-api --desired-count 1 > /dev/null
aws ecs wait services-stable --cluster trip-coordinator-dev-api --services trip-coordinator-dev-api

echo "Site address:"
terraform -chdir="$terraform_dir" output -raw application_url
echo

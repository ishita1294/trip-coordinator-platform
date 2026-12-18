#!/usr/bin/env bash
set -euo pipefail

export AWS_PROFILE="${AWS_PROFILE:-trip-coordinator-dev}"
export AWS_REGION=us-east-1
export AWS_DEFAULT_REGION=us-east-1

echo "Scaling the API service down to 0..."
aws ecs update-service --cluster trip-coordinator-dev-api --service trip-coordinator-dev-api --desired-count 0 > /dev/null
aws ecs wait services-stable --cluster trip-coordinator-dev-api --services trip-coordinator-dev-api

echo "Stopping the database..."
status=$(aws rds describe-db-instances --db-instance-identifier trip-coordinator-dev-postgres --query 'DBInstances[0].DBInstanceStatus' --output text)
if [ "$status" = "stopped" ] || [ "$status" = "stopping" ]; then
  echo "Database is already $status."
else
  if [ "$status" = "starting" ]; then
    echo "Database is still starting, waiting before stopping it..."
    aws rds wait db-instance-available --db-instance-identifier trip-coordinator-dev-postgres
  fi
  aws rds stop-db-instance --db-instance-identifier trip-coordinator-dev-postgres > /dev/null
  echo "Database is stopping."
fi

echo "Note: AWS starts a stopped database again after 7 days, so run this script again if needed."

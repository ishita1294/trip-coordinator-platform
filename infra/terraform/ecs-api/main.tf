terraform {
  required_version = ">= 1.10, < 2.0.0"
  backend "s3" {
    key          = "ecs-api/terraform.tfstate"
    use_lockfile = true
    encrypt      = true
  }
  required_providers {
    aws = { source = "hashicorp/aws", version = "~> 6.0" }
  }
}

provider "aws" {
  region              = var.aws_region
  allowed_account_ids = var.allowed_account_ids
}

variable "image_tag" {
  type    = string
  default = null
  validation {
    condition     = var.image_tag == null ? true : can(regex("^verified-[a-f0-9]{64}$", var.image_tag))
    error_message = "Use an immutable tag derived from the verified local image ID."
  }
}
variable "create_ecs_service_linked_role" {
  type        = bool
  description = "Set only after authorized preflight verifies whether the account ECS service-linked role already exists."
}

# Generated only from the running, reviewed app. Secret-bearing values are rejected.
variable "runtime_environment" {
  type = map(string)
  validation {
    condition     = lookup(var.runtime_environment, "DOCUMENT_PROCESSING_WORKER_LEASE_SECONDS", "240") == "240"
    error_message = "The API recovery lease must match the 240-second document worker lease."
  }
  validation {
    condition = alltrue([for key in keys(var.runtime_environment) :
      !can(regex("(PASSWORD|API_KEY|ACCESS_KEY_ID|SECRET_ACCESS_KEY|SESSION_TOKEN)$", key)) &&
      !contains(["AWS_PROFILE", "AWS_CONFIG_FILE", "AWS_SHARED_CREDENTIALS_FILE"], key)
    ])
    error_message = "Only non-secret application settings and secret identifiers are permitted."
  }
  validation {
    condition = (
      lookup(var.runtime_environment, "SPRING_JPA_HIBERNATE_DDL_AUTO", "") == "validate" &&
      lookup(var.runtime_environment, "SPRING_SQL_INIT_MODE", "") == "never" &&
      contains(["false", "true"], lookup(var.runtime_environment, "DOCUMENT_PROCESSING_PUBLISHER_ENABLED", "")) &&
      lookup(var.runtime_environment, "RUNTIME_SECRETS_ENABLED", "") == "true" &&
      lookup(var.runtime_environment, "APP_DOCUMENT_STORAGE_PROVIDER", "") == "s3" &&
      lookup(var.runtime_environment, "SERVER_ADDRESS", "") == "127.0.0.1" &&
      lookup(var.runtime_environment, "AWS_REGION", "") == var.aws_region &&
      lookup(var.runtime_environment, "AWS_EC2_METADATA_DISABLED", "") == "true" &&
      can(regex("^jdbc:postgresql://[a-z0-9.-]+:5432/tripcoordinator\\?sslmode=require$", lookup(var.runtime_environment, "SPRING_DATASOURCE_URL", "")))
    )
    error_message = "AWS-DEV datasource/TLS/secret loading/storage/schema/publisher invariants changed."
  }
}

data "aws_caller_identity" "current" {}
data "aws_secretsmanager_secret" "openai" { name = "trip-coordinator-dev-document-processing-openai" }
data "aws_secretsmanager_secret" "google_maps" { name = "trip-coordinator-dev-api-google-maps" }
data "aws_sqs_queue" "document_processing" { name = "trip-coordinator-dev-document-processing" }

locals {
  name    = "trip-coordinator-dev-api"
  tags    = { Project = "trip-coordinator", Environment = "aws-dev", Hosting = "ecs-fargate" }
  region  = var.aws_region
  account = data.aws_caller_identity.current.account_id
  task_trust = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Effect = "Allow", Principal = { Service = "ecs-tasks.amazonaws.com" }, Action = "sts:AssumeRole"
      Condition = {
        StringEquals = { "aws:SourceAccount" = local.account }
        ArnLike      = { "aws:SourceArn" = "arn:aws:ecs:${local.region}:${local.account}:*" }
      }
    }]
  })
  runtime_policy = {
    Statement = [
      {
        Sid      = "ReadRuntimeSecrets"
        Effect   = "Allow"
        Action   = ["secretsmanager:GetSecretValue"]
        Resource = [var.database_secret_arn, data.aws_secretsmanager_secret.openai.arn, data.aws_secretsmanager_secret.google_maps.arn]
      },
      {
        Sid      = "DocumentObjects"
        Effect   = "Allow"
        Action   = ["s3:GetObject", "s3:PutObject", "s3:DeleteObject"]
        Resource = ["arn:aws:s3:::${var.documents_bucket_name}/trips/*/documents/*"]
      },
      {
        Sid      = "PublishDocumentJobs"
        Effect   = "Allow"
        Action   = ["sqs:SendMessage"]
        Resource = [data.aws_sqs_queue.document_processing.arn]
      }
    ]
  }
  # Existing image has bash, but neither curl nor wget. Do not rebuild it just for a probe.
  readiness_command = "bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080; printf \"GET /actuator/health/readiness HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n\" >&3; IFS= read -r status <&3; [[ \"$status\" == *\" 200 \"* ]]'"
}

resource "aws_ecr_repository" "app" {
  name                 = local.name
  image_tag_mutability = "IMMUTABLE"
  force_delete         = false
  encryption_configuration { encryption_type = "AES256" }
  tags = local.tags
}
resource "aws_ecr_lifecycle_policy" "untagged" {
  repository = aws_ecr_repository.app.name
  policy = jsonencode({ rules = [{
    rulePriority = 1
    description  = "Remove only untagged images after fourteen days; retain tagged rollback images"
    selection    = { tagStatus = "untagged", countType = "sinceImagePushed", countUnit = "days", countNumber = 14 }
    action       = { type = "expire" }
  }] })
}
resource "aws_cloudwatch_log_group" "app" {
  name              = "/ecs/${local.name}"
  retention_in_days = 7
  tags              = local.tags
}
resource "aws_ecs_cluster" "app" {
  name = local.name
  # Create the reviewed account service role first; avoid implicit/racing creation.
  depends_on = [aws_iam_service_linked_role.ecs]
  setting {
    name  = "containerInsights"
    value = "disabled"
  }
  tags = local.tags
}
resource "aws_iam_service_linked_role" "ecs" {
  count            = var.create_ecs_service_linked_role ? 1 : 0
  aws_service_name = "ecs.amazonaws.com"
  # This role is account-wide. Do not delete it during app teardown.
  lifecycle { prevent_destroy = true }
}
resource "aws_iam_role" "task" {
  name               = "${local.name}-ecs-task"
  assume_role_policy = local.task_trust
  tags               = local.tags
}
resource "aws_iam_role_policy" "task" {
  name = "runtime-and-private-session"
  role = aws_iam_role.task.id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = concat(local.runtime_policy.Statement, [{
      Sid    = "SessionManagerChannels"
      Effect = "Allow"
      Action = ["ssmmessages:CreateControlChannel", "ssmmessages:CreateDataChannel", "ssmmessages:OpenControlChannel", "ssmmessages:OpenDataChannel"]
      # AWS requires Resource * for these four channel actions; no other SSM rights.
      Resource = "*"
    }])
  })
}
resource "aws_iam_role" "execution" {
  name               = "${local.name}-ecs-execution"
  assume_role_policy = local.task_trust
  tags               = local.tags
}
resource "aws_iam_role_policy" "execution" {
  name = "pull-this-image-and-write-this-log-group"
  role = aws_iam_role.execution.id
  policy = jsonencode({ Version = "2012-10-17", Statement = [
    { Effect = "Allow", Action = ["ecr:GetAuthorizationToken"], Resource = "*" },
    { Effect = "Allow", Action = ["ecr:BatchCheckLayerAvailability", "ecr:GetDownloadUrlForLayer", "ecr:BatchGetImage"], Resource = aws_ecr_repository.app.arn },
    { Effect = "Allow", Action = ["logs:CreateLogStream", "logs:PutLogEvents"], Resource = "${aws_cloudwatch_log_group.app.arn}:*" }
  ] })
}
resource "aws_security_group" "app" {
  name        = "${local.name}-fargate"
  description = "No inbound access; frontend uses IAM-authenticated Session Manager forwarding"
  vpc_id      = var.vpc_id
  tags        = local.tags
}
resource "aws_vpc_security_group_egress_rule" "https" {
  security_group_id = aws_security_group.app.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = 443
  to_port           = 443
  description       = "Google, OpenAI, Cognito, AWS APIs, ECR and Session Manager"
}
resource "aws_vpc_security_group_egress_rule" "database" {
  security_group_id            = aws_security_group.app.id
  referenced_security_group_id = var.database_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}
resource "aws_vpc_security_group_ingress_rule" "database" {
  security_group_id            = var.database_security_group_id
  referenced_security_group_id = aws_security_group.app.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
  description                  = "Fargate application private PostgreSQL; existing rollback rule retained"
}
resource "aws_ecs_task_definition" "app" {
  skip_destroy = true # Keep registered rollback revisions when networking creates a new revision.
  lifecycle {
    create_before_destroy = true
    precondition {
      condition     = var.deployed_image_digest != null || var.image_tag != null
      error_message = "Pin a verified existing image tag or digest before creating a task definition."
    }
  }
  family                   = local.name
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = "1024"
  memory                   = "4096"
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.task.arn
  runtime_platform {
    cpu_architecture        = "ARM64"
    operating_system_family = "LINUX"
  }
  container_definitions = jsonencode([{
    name = "app"
    # The verified commercial-region URL is deterministic, so reviewers can inspect
    # the complete non-secret container definition in the saved plan before apply.
    image     = var.deployed_image_digest != null ? "${local.account}.dkr.ecr.${local.region}.amazonaws.com/${aws_ecr_repository.app.name}@${var.deployed_image_digest}" : "${local.account}.dkr.ecr.${local.region}.amazonaws.com/${aws_ecr_repository.app.name}:${var.image_tag}"
    essential = true
    environment = concat([for key in sort(keys(var.runtime_environment)) : { name = key, value = key == "SERVER_ADDRESS" && var.permanent_access_enabled ? "0.0.0.0" : var.runtime_environment[key] } if !contains(["DOCUMENT_PROCESSING_WORKER_LEASE_SECONDS", "JAVA_TOOL_OPTIONS"], key)], [
      { name = "JAVA_TOOL_OPTIONS", value = lookup(var.runtime_environment, "JAVA_TOOL_OPTIONS", "-Xmx2g") },
      { name = "DOCUMENT_PROCESSING_WORKER_LEASE_SECONDS", value = "240" }
    ])
    # Permanent access exposes only the private load balancer; the default remains tunnel-only.
    portMappings           = var.permanent_access_enabled ? [{ containerPort = 8080, hostPort = 8080, protocol = "tcp" }] : []
    linuxParameters        = { initProcessEnabled = true }
    readonlyRootFilesystem = false # Required for the managed ECS Exec agent.
    stopTimeout            = 120
    healthCheck            = { command = ["CMD-SHELL", local.readiness_command], interval = 30, timeout = 5, retries = 3, startPeriod = 120 }
    logConfiguration = {
      logDriver = "awslogs"
      options = {
        "awslogs-group"         = aws_cloudwatch_log_group.app.name
        "awslogs-region"        = local.region
        "awslogs-stream-prefix" = "app"
        "mode"                  = "non-blocking"
        "max-buffer-size"       = "4m"
      }
    }
  }])
  tags = local.tags
}
resource "aws_ecs_service" "app" {
  name             = local.name
  cluster          = aws_ecs_cluster.app.id
  task_definition  = aws_ecs_task_definition.app.arn
  launch_type      = "FARGATE"
  platform_version = "1.4.0"
  # Provision stopped. Explicit operator cutover/start controls compute and dispatch.
  desired_count                      = 0
  enable_execute_command             = true
  deployment_minimum_healthy_percent = 0
  deployment_maximum_percent         = 100
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }
  network_configuration {
    subnets          = var.permanent_access_enabled ? [var.hosting_private_subnets[1]] : [var.public_subnet_id]
    security_groups  = [aws_security_group.app.id]
    assign_public_ip = !var.permanent_access_enabled
  }
  dynamic "load_balancer" {
    for_each = var.permanent_access_enabled ? [1] : []
    content {
      target_group_arn = aws_lb_target_group.https_api[0].arn
      container_name   = "app"
      container_port   = 8080
    }
  }
  lifecycle { ignore_changes = [desired_count] }
  depends_on = [aws_iam_role_policy.task, aws_iam_role_policy.execution, aws_vpc_security_group_ingress_rule.database, aws_iam_service_linked_role.ecs, aws_lb_listener.https_api]
  tags       = local.tags
}
output "repository_url" { value = aws_ecr_repository.app.repository_url }
output "cluster_name" { value = aws_ecs_cluster.app.name }
output "service_name" { value = aws_ecs_service.app.name }
output "task_definition_arn" { value = aws_ecs_task_definition.app.arn }

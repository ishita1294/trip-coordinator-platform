variable "aws_region" {
  description = "AWS region for the API hosting."
  type        = string
  default     = "us-east-1"
}

variable "allowed_account_ids" {
  description = "AWS account IDs this configuration may be applied to."
  type        = list(string)
}

variable "vpc_id" {
  description = "Existing VPC for the API and its load balancer."
  type        = string
}

variable "database_security_group_id" {
  description = "Security group of the existing PostgreSQL instance."
  type        = string
}

variable "public_subnet_id" {
  description = "Existing public subnet for the ECS task, which always gets a public IP because the private subnets have no NAT gateway."
  type        = string
}

variable "database_secret_arn" {
  description = "ARN of the Secrets Manager secret holding the database master credentials."
  type        = string
}

variable "documents_bucket_name" {
  description = "Name of the existing travel document bucket."
  type        = string
}

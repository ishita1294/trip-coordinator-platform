variable "aws_region" {
  description = "AWS region for the Cognito user pool."
  type        = string
  default     = "us-east-1"
}

variable "allowed_account_ids" {
  description = "AWS account IDs this configuration may be applied to."
  type        = list(string)
}

variable "cognito_domain_prefix" {
  description = "Prefix of the Cognito hosted login domain; must be unique across AWS."
  type        = string
}

terraform {
  required_version = ">= 1.10, < 2.0.0"
  backend "s3" {
    key          = "auth/terraform.tfstate"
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
variable "hosted_app_origins" {
  description = "Approved HTTPS origins, without a trailing slash. Local callbacks remain registered."
  type        = set(string)
  default     = []
  validation {
    condition     = alltrue([for origin in var.hosted_app_origins : can(regex("^https://[a-zA-Z0-9.-]+$", origin))])
    error_message = "Supply HTTPS origins only, without paths, credentials or query strings."
  }
}
resource "aws_cognito_user_pool" "travel" {
  name                     = "trip-coordinator-dev-users"
  username_attributes      = ["email"]
  auto_verified_attributes = ["email"]
  user_pool_tier           = "ESSENTIALS"
  username_configuration { case_sensitive = false }
  password_policy {
    minimum_length    = 12
    require_lowercase = true
    require_uppercase = true
    require_numbers   = true
    require_symbols   = true
  }
  account_recovery_setting {
    recovery_mechanism {
      name     = "verified_email"
      priority = 1
    }
  }
  tags = { Application = "trip-coordinator", Environment = "dev" }
}
resource "aws_cognito_resource_server" "api" {
  user_pool_id = aws_cognito_user_pool.travel.id
  identifier   = "travel"
  name         = "Travel Intelligence API"
  scope {
    scope_name        = "api"
    scope_description = "Authenticated trip API access; PostgreSQL roles enforce resource permissions"
  }
}
resource "aws_cognito_user_pool_client" "spa" {
  name                                 = "trip-coordinator-dev-spa"
  user_pool_id                         = aws_cognito_user_pool.travel.id
  generate_secret                      = false
  allowed_oauth_flows_user_pool_client = true
  allowed_oauth_flows                  = ["code"]
  allowed_oauth_scopes                 = ["openid", "email", "profile", "travel/api"]
  supported_identity_providers         = ["COGNITO"]
  callback_urls                        = concat(["http://localhost:5173/auth/callback", "http://localhost:5174/auth/callback"], [for origin in sort(tolist(var.hosted_app_origins)) : "${origin}/auth/callback"])
  logout_urls                          = concat(["http://localhost:5173/", "http://localhost:5174/"], [for origin in sort(tolist(var.hosted_app_origins)) : "${origin}/"])
  access_token_validity                = 15
  id_token_validity                    = 15
  refresh_token_validity               = 1
  token_validity_units {
    access_token  = "minutes"
    id_token      = "minutes"
    refresh_token = "days"
  }
  enable_token_revocation       = true
  prevent_user_existence_errors = "ENABLED"
  depends_on                    = [aws_cognito_resource_server.api]
}
resource "aws_cognito_user_pool_domain" "login" {
  domain                = var.cognito_domain_prefix
  user_pool_id          = aws_cognito_user_pool.travel.id
  managed_login_version = 2
}
resource "aws_cognito_managed_login_branding" "spa" {
  user_pool_id                = aws_cognito_user_pool.travel.id
  client_id                   = aws_cognito_user_pool_client.spa.id
  use_cognito_provided_values = true
}
output "issuer" { value = "https://cognito-idp.${var.aws_region}.amazonaws.com/${aws_cognito_user_pool.travel.id}" }
output "client_id" { value = aws_cognito_user_pool_client.spa.id }
output "domain" { value = "https://${aws_cognito_user_pool_domain.login.domain}.auth.${var.aws_region}.amazoncognito.com" }
output "api_scope" { value = "travel/api" }

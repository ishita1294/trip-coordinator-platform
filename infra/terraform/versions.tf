terraform {
  required_version = ">= 1.10, < 2.0.0"

  backend "s3" {
    key          = "root/terraform.tfstate"
    use_lockfile = true
    encrypt      = true
  }

  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

# Credentials come from the normal AWS provider credential chain.
provider "aws" {
  region = var.aws_region
}

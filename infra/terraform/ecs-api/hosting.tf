# Opt-in permanent AWS-DEV entry point. Existing resources stay in their current state.
variable "permanent_access_enabled" {
  type    = bool
  default = false
}
variable "deployed_image_digest" {
  description = "Pin the currently deployed API image; hosting does not require an application rebuild."
  type        = string
  default     = null
  validation {
    condition     = var.deployed_image_digest == null ? true : can(regex("^sha256:[a-f0-9]{64}$", var.deployed_image_digest))
    error_message = "Use the verified deployed SHA256 image digest."
  }
}
variable "hosting_private_subnets" {
  description = "Existing private subnets for the load balancer, in us-east-1a and us-east-1b, in that order."
  type        = list(string)
  validation {
    condition     = length(var.hosting_private_subnets) == 2 && length(distinct(var.hosting_private_subnets)) == 2
    error_message = "Two different existing private subnets are required."
  }
}

locals {
  hosting_count = var.permanent_access_enabled ? 1 : 0
  # AWS-managed policies: no API caching; forward Authorization, query strings and cookies,
  # but use the origin's Host header rather than the CloudFront viewer hostname.
  no_cache_policy    = "413f1600-8b8f-4c8f-88a2-c6dc79fb4bd8"
  api_headers_policy = "b689b0a8-53d0-40ab-baf2-68738e2966ac"
}
data "aws_ec2_managed_prefix_list" "cloudfront" {
  count = local.hosting_count
  name  = "com.amazonaws.global.cloudfront.origin-facing"
}
resource "aws_security_group" "https_origin" {
  count       = local.hosting_count
  name        = "trip-coordinator-dev-cloudfront-origin"
  description = "Private ALB accessible only from CloudFront origin connections"
  vpc_id      = var.vpc_id
  tags        = local.tags
}
resource "aws_vpc_security_group_ingress_rule" "cloudfront" {
  count             = local.hosting_count
  security_group_id = aws_security_group.https_origin[0].id
  prefix_list_id    = data.aws_ec2_managed_prefix_list.cloudfront[0].id
  ip_protocol       = "tcp"
  from_port         = 80
  to_port           = 80
}
resource "aws_vpc_security_group_egress_rule" "origin_to_api" {
  count                        = local.hosting_count
  security_group_id            = aws_security_group.https_origin[0].id
  referenced_security_group_id = aws_security_group.app.id
  ip_protocol                  = "tcp"
  from_port                    = 8080
  to_port                      = 8080
}
resource "aws_vpc_security_group_ingress_rule" "private_api" {
  count                        = local.hosting_count
  security_group_id            = aws_security_group.app.id
  referenced_security_group_id = aws_security_group.https_origin[0].id
  ip_protocol                  = "tcp"
  from_port                    = 8080
  to_port                      = 8080
}
resource "aws_lb" "https_api" {
  count                      = local.hosting_count
  name                       = "trip-coordinator-dev-web"
  internal                   = true
  load_balancer_type         = "application"
  security_groups            = [aws_security_group.https_origin[0].id]
  subnets                    = var.hosting_private_subnets
  idle_timeout               = 300
  drop_invalid_header_fields = true
  tags                       = local.tags
}
resource "aws_lb_target_group" "https_api" {
  count                = local.hosting_count
  name                 = "trip-coordinator-dev-web"
  port                 = 8080
  protocol             = "HTTP"
  target_type          = "ip"
  vpc_id               = var.vpc_id
  deregistration_delay = 30
  health_check {
    path                = "/actuator/health/readiness"
    matcher             = "200"
    interval            = 30
    healthy_threshold   = 2
    unhealthy_threshold = 3
  }
  tags = local.tags
}
resource "aws_lb_listener" "https_api" {
  count             = local.hosting_count
  load_balancer_arn = aws_lb.https_api[0].arn
  port              = 80
  protocol          = "HTTP"
  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.https_api[0].arn
  }
}
resource "aws_cloudfront_vpc_origin" "api" {
  count = local.hosting_count
  vpc_origin_endpoint_config {
    name                   = "trip-coordinator-dev-api"
    arn                    = aws_lb.https_api[0].arn
    http_port              = 80
    https_port             = 443
    origin_protocol_policy = "http-only"
    origin_ssl_protocols {
      items    = ["TLSv1.2"]
      quantity = 1
    }
  }
  depends_on = [aws_lb_listener.https_api, aws_vpc_security_group_ingress_rule.cloudfront]
  tags       = local.tags
}
resource "aws_s3_bucket" "frontend" {
  count         = local.hosting_count
  bucket_prefix = "trip-coordinator-dev-web-"
  force_destroy = false
  tags          = local.tags
}
resource "aws_s3_bucket_public_access_block" "frontend" {
  count                   = local.hosting_count
  bucket                  = aws_s3_bucket.frontend[0].id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}
resource "aws_s3_bucket_versioning" "frontend" {
  count  = local.hosting_count
  bucket = aws_s3_bucket.frontend[0].id
  versioning_configuration { status = "Enabled" }
}
resource "aws_s3_bucket_server_side_encryption_configuration" "frontend" {
  count  = local.hosting_count
  bucket = aws_s3_bucket.frontend[0].id
  rule {
    apply_server_side_encryption_by_default { sse_algorithm = "AES256" }
  }
}
resource "aws_cloudfront_origin_access_control" "frontend" {
  count                             = local.hosting_count
  name                              = "trip-coordinator-dev-web"
  origin_access_control_origin_type = "s3"
  signing_behavior                  = "always"
  signing_protocol                  = "sigv4"
}
resource "aws_cloudfront_function" "routing" {
  for_each = var.permanent_access_enabled ? toset(["api", "spa"]) : toset([])
  name     = "trip-coordinator-dev-${each.key}"
  runtime  = "cloudfront-js-2.0"
  publish  = true
  code     = file("${path.module}/edge/${each.key}.js")
}
resource "aws_cloudfront_response_headers_policy" "frontend" {
  count = local.hosting_count
  name  = "trip-coordinator-dev-web"
  security_headers_config {
    content_type_options { override = true }
    frame_options {
      frame_option = "DENY"
      override     = true
    }
    referrer_policy {
      referrer_policy = "strict-origin-when-cross-origin"
      override        = true
    }
    strict_transport_security {
      access_control_max_age_sec = 31536000
      override                   = true
    }
  }
}
resource "aws_cloudfront_distribution" "web" {
  count               = local.hosting_count
  enabled             = true
  is_ipv6_enabled     = true
  comment             = "Permanent AWS-DEV application; pay-as-you-go"
  default_root_object = "index.html"
  price_class         = "PriceClass_100"
  origin {
    origin_id                = "frontend"
    domain_name              = aws_s3_bucket.frontend[0].bucket_regional_domain_name
    origin_access_control_id = aws_cloudfront_origin_access_control.frontend[0].id
    s3_origin_config { origin_access_identity = "" }
  }
  origin {
    origin_id           = "api"
    domain_name         = aws_lb.https_api[0].dns_name
    connection_attempts = 1
    connection_timeout  = 10
    vpc_origin_config {
      vpc_origin_id            = aws_cloudfront_vpc_origin.api[0].id
      origin_read_timeout      = 120
      origin_keepalive_timeout = 5
    }
  }
  default_cache_behavior {
    target_origin_id           = "frontend"
    viewer_protocol_policy     = "redirect-to-https"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    cache_policy_id            = local.no_cache_policy
    compress                   = true
    response_headers_policy_id = aws_cloudfront_response_headers_policy.frontend[0].id
    function_association {
      event_type   = "viewer-request"
      function_arn = aws_cloudfront_function.routing["spa"].arn
    }
  }
  dynamic "ordered_cache_behavior" {
    for_each = ["/api", "/api/*"]
    content {
      path_pattern               = ordered_cache_behavior.value
      target_origin_id           = "api"
      viewer_protocol_policy     = "https-only"
      allowed_methods            = ["GET", "HEAD", "OPTIONS", "PUT", "POST", "PATCH", "DELETE"]
      cached_methods             = ["GET", "HEAD"]
      cache_policy_id            = local.no_cache_policy
      origin_request_policy_id   = local.api_headers_policy
      response_headers_policy_id = aws_cloudfront_response_headers_policy.frontend[0].id
      compress                   = true
      function_association {
        event_type   = "viewer-request"
        function_arn = aws_cloudfront_function.routing["api"].arn
      }
    }
  }
  ordered_cache_behavior {
    path_pattern               = "/assets/*"
    target_origin_id           = "frontend"
    viewer_protocol_policy     = "redirect-to-https"
    allowed_methods            = ["GET", "HEAD"]
    cached_methods             = ["GET", "HEAD"]
    cache_policy_id            = "658327ea-f89d-4fab-a63d-7e88639e58f6"
    compress                   = true
    response_headers_policy_id = aws_cloudfront_response_headers_policy.frontend[0].id
  }
  # Preserve API status codes and never cache another user's errors.
  dynamic "custom_error_response" {
    for_each = toset(["400", "403", "404", "405", "414", "416", "500", "501", "502", "503", "504"])
    content {
      error_code            = tonumber(custom_error_response.value)
      error_caching_min_ttl = 0
    }
  }
  restrictions {
    geo_restriction { restriction_type = "none" }
  }
  viewer_certificate { cloudfront_default_certificate = true }
  tags = local.tags

  # Keeps the hostname if the toggle is flipped off by accident.
  lifecycle { prevent_destroy = true }
}
resource "aws_s3_bucket_policy" "frontend" {
  count  = local.hosting_count
  bucket = aws_s3_bucket.frontend[0].id
  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [{
      Sid       = "ReadOnlyFromThisDistribution", Effect = "Allow"
      Principal = { Service = "cloudfront.amazonaws.com" }
      Action    = "s3:GetObject", Resource = "${aws_s3_bucket.frontend[0].arn}/*"
      Condition = { StringEquals = { "AWS:SourceArn" = aws_cloudfront_distribution.web[0].arn } }
    }]
  })
  depends_on = [aws_s3_bucket_public_access_block.frontend]
}
output "application_url" {
  value = var.permanent_access_enabled ? "https://${aws_cloudfront_distribution.web[0].domain_name}" : null
}
output "frontend_bucket" {
  value = var.permanent_access_enabled ? aws_s3_bucket.frontend[0].id : null
}
output "frontend_distribution_id" {
  value = var.permanent_access_enabled ? aws_cloudfront_distribution.web[0].id : null
}

# AWS side of snapsort (basic-design 7-3, detailed-design 外部IF Cognito / S3):
# a private bucket, an identity pool with guest access, and a guest role that may only
# PutObject under {bucket}/{base_prefix}/*.

data "aws_partition" "current" {}

locals {
  guest_role_name = "snapsort-guest-role"
  upload_arn      = "arn:${data.aws_partition.current.partition}:s3:::${aws_s3_bucket.photos.id}/${var.base_prefix}/*"
}

# ---------------------------------------------------------------- S3 bucket

resource "aws_s3_bucket" "photos" {
  bucket        = var.bucket_name
  force_destroy = var.force_destroy
}

resource "aws_s3_bucket_public_access_block" "photos" {
  bucket = aws_s3_bucket.photos.id

  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

# ACLs off: the bucket owner owns every object.
resource "aws_s3_bucket_ownership_controls" "photos" {
  bucket = aws_s3_bucket.photos.id

  rule {
    object_ownership = "BucketOwnerEnforced"
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "photos" {
  bucket = aws_s3_bucket.photos.id

  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm = "AES256" # SSE-S3
    }
  }
}

# Refuse plain HTTP requests (the app only uses HTTPS).
data "aws_iam_policy_document" "bucket" {
  statement {
    sid       = "DenyInsecureTransport"
    effect    = "Deny"
    actions   = ["s3:*"]
    resources = [aws_s3_bucket.photos.arn, "${aws_s3_bucket.photos.arn}/*"]

    principals {
      type        = "*"
      identifiers = ["*"]
    }

    condition {
      test     = "Bool"
      variable = "aws:SecureTransport"
      values   = ["false"]
    }
  }
}

resource "aws_s3_bucket_policy" "photos" {
  bucket = aws_s3_bucket.photos.id
  policy = data.aws_iam_policy_document.bucket.json

  # Block Public Access must be in place first, so this policy is never judged "public" mid-apply.
  depends_on = [aws_s3_bucket_public_access_block.photos]
}

resource "aws_s3_bucket_lifecycle_configuration" "photos" {
  bucket = aws_s3_bucket.photos.id

  # Uploads are single PutObject calls, but clean up any stray multipart parts anyway.
  rule {
    id     = "abort-incomplete-multipart"
    status = "Enabled"

    filter {}

    abort_incomplete_multipart_upload {
      days_after_initiation = 1
    }
  }

  dynamic "rule" {
    for_each = var.expiration_days > 0 ? [var.expiration_days] : []

    content {
      id     = "expire-photos"
      status = "Enabled"

      filter {
        prefix = "${var.base_prefix}/"
      }

      expiration {
        days = rule.value
      }
    }
  }
}

# ---------------------------------------------------------------- Cognito identity pool

resource "aws_cognito_identity_pool" "guest" {
  identity_pool_name               = "snapsort"
  allow_unauthenticated_identities = true
  # The app uses the enhanced flow (GetId -> GetCredentialsForIdentity) only.
  allow_classic_flow = false
}

data "aws_iam_policy_document" "guest_trust" {
  statement {
    effect  = "Allow"
    actions = ["sts:AssumeRoleWithWebIdentity"]

    principals {
      type        = "Federated"
      identifiers = ["cognito-identity.amazonaws.com"]
    }

    condition {
      test     = "StringEquals"
      variable = "cognito-identity.amazonaws.com:aud"
      values   = [aws_cognito_identity_pool.guest.id]
    }

    condition {
      test     = "ForAnyValue:StringLike"
      variable = "cognito-identity.amazonaws.com:amr"
      values   = ["unauthenticated"]
    }
  }
}

resource "aws_iam_role" "guest" {
  name               = local.guest_role_name
  description        = "snapsort app guests: PutObject under ${var.base_prefix}/ only"
  assume_role_policy = data.aws_iam_policy_document.guest_trust.json
}

# Write only. No read, list, delete or ACL changes.
data "aws_iam_policy_document" "guest_upload" {
  statement {
    sid       = "UploadPhotos"
    effect    = "Allow"
    actions   = ["s3:PutObject"]
    resources = [local.upload_arn]
  }
}

resource "aws_iam_role_policy" "guest_upload" {
  name   = "snapsort-put-object"
  role   = aws_iam_role.guest.id
  policy = data.aws_iam_policy_document.guest_upload.json
}

resource "aws_cognito_identity_pool_roles_attachment" "guest" {
  identity_pool_id = aws_cognito_identity_pool.guest.id

  roles = {
    unauthenticated = aws_iam_role.guest.arn
  }
}

# ---------------------------------------------------------------- Cost alert (optional)

resource "aws_budgets_budget" "monthly" {
  count = var.budget_email == "" ? 0 : 1

  name         = "snapsort-monthly"
  budget_type  = "COST"
  limit_amount = tostring(var.budget_limit_usd)
  limit_unit   = "USD"
  time_unit    = "MONTHLY"

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 80
    threshold_type             = "PERCENTAGE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.budget_email]
  }

  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 100
    threshold_type             = "PERCENTAGE"
    notification_type          = "FORECASTED"
    subscriber_email_addresses = [var.budget_email]
  }
}

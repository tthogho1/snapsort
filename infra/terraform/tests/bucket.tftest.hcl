# Integration tests: S3 bucket hardening, lifecycle, budget, force_destroy.
# Spec: docs/tests/integration/aws-configuration-flow.md

mock_provider "aws" {
  override_during = plan

  mock_data "aws_partition" {
    defaults = { partition = "aws" }
  }
  mock_data "aws_iam_policy_document" {
    defaults = { json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}" }
  }
  mock_resource "aws_s3_bucket" {
    defaults = { id = "snapsort-test", arn = "arn:aws:s3:::snapsort-test" }
  }
}

variables {
  bucket_name      = "snapsort-test"
  aws_region       = "ap-northeast-1"
  base_prefix      = "snapsort"
  expiration_days  = 0
  budget_email     = ""
  budget_limit_usd = 5
  force_destroy    = false
}

# IT-AWS-008
run "IT_AWS_008_public_access_blocked_default" {
  command = plan

  assert {
    condition     = aws_s3_bucket_public_access_block.photos.bucket == aws_s3_bucket.photos.id
    error_message = "IT-AWS-008: block targets this bucket"
  }
  assert {
    condition = (
      aws_s3_bucket_public_access_block.photos.block_public_acls == true &&
      aws_s3_bucket_public_access_block.photos.block_public_policy == true &&
      aws_s3_bucket_public_access_block.photos.ignore_public_acls == true &&
      aws_s3_bucket_public_access_block.photos.restrict_public_buckets == true
    )
    error_message = "IT-AWS-008: all four public access settings true"
  }
}

# IT-AWS-008 (optional features enabled)
run "IT_AWS_008_public_access_blocked_with_options" {
  command = plan

  variables {
    expiration_days = 365
    budget_email    = "alerts@example.com"
  }

  assert {
    condition = (
      aws_s3_bucket_public_access_block.photos.block_public_acls == true &&
      aws_s3_bucket_public_access_block.photos.block_public_policy == true &&
      aws_s3_bucket_public_access_block.photos.ignore_public_acls == true &&
      aws_s3_bucket_public_access_block.photos.restrict_public_buckets == true
    )
    error_message = "IT-AWS-008: still blocked with options on"
  }
}

# IT-AWS-009
run "IT_AWS_009_ownership_and_encryption" {
  command = plan

  assert {
    condition     = one(aws_s3_bucket_ownership_controls.photos.rule).object_ownership == "BucketOwnerEnforced"
    error_message = "IT-AWS-009: BucketOwnerEnforced"
  }
  assert {
    condition     = length(aws_s3_bucket_server_side_encryption_configuration.photos.rule) == 1
    error_message = "IT-AWS-009: exactly one encryption rule"
  }
  assert {
    condition     = one(one(aws_s3_bucket_server_side_encryption_configuration.photos.rule).apply_server_side_encryption_by_default).sse_algorithm == "AES256"
    error_message = "IT-AWS-009: SSE-S3 (AES256), not KMS"
  }
}

# IT-AWS-010
run "IT_AWS_010_deny_insecure_transport" {
  command = plan

  assert {
    condition     = length(data.aws_iam_policy_document.bucket.statement) == 1
    error_message = "IT-AWS-010: only the Deny statement (no Allow for guests)"
  }
  assert {
    condition     = data.aws_iam_policy_document.bucket.statement[0].sid == "DenyInsecureTransport"
    error_message = "IT-AWS-010: sid"
  }
  assert {
    condition     = data.aws_iam_policy_document.bucket.statement[0].effect == "Deny"
    error_message = "IT-AWS-010: effect Deny"
  }
  assert {
    condition     = data.aws_iam_policy_document.bucket.statement[0].actions == toset(["s3:*"])
    error_message = "IT-AWS-010: actions s3:*"
  }
  assert {
    condition     = data.aws_iam_policy_document.bucket.statement[0].resources == toset(["arn:aws:s3:::snapsort-test", "arn:aws:s3:::snapsort-test/*"])
    error_message = "IT-AWS-010: bucket ARN and its objects"
  }
  assert {
    condition = (
      one(data.aws_iam_policy_document.bucket.statement[0].principals).type == "*" &&
      one(data.aws_iam_policy_document.bucket.statement[0].principals).identifiers == toset(["*"])
    )
    error_message = "IT-AWS-010: principal *"
  }
  assert {
    condition = (
      one(data.aws_iam_policy_document.bucket.statement[0].condition).test == "Bool" &&
      one(data.aws_iam_policy_document.bucket.statement[0].condition).variable == "aws:SecureTransport" &&
      tolist(one(data.aws_iam_policy_document.bucket.statement[0].condition).values) == tolist(["false"])
    )
    error_message = "IT-AWS-010: Bool aws:SecureTransport false"
  }
  # NOTE: the depends_on on aws_s3_bucket_policy.photos cannot be asserted from HCL tests.
}

# IT-AWS-011
run "IT_AWS_011_default_lifecycle" {
  command = plan

  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.photos.rule) == 1
    error_message = "IT-AWS-011: exactly one rule"
  }
  assert {
    condition     = one(aws_s3_bucket_lifecycle_configuration.photos.rule).id == "abort-incomplete-multipart"
    error_message = "IT-AWS-011: rule id"
  }
  assert {
    condition     = one(aws_s3_bucket_lifecycle_configuration.photos.rule).status == "Enabled"
    error_message = "IT-AWS-011: Enabled"
  }
  assert {
    condition     = one(one(aws_s3_bucket_lifecycle_configuration.photos.rule).abort_incomplete_multipart_upload).days_after_initiation == 1
    error_message = "IT-AWS-011: days_after_initiation 1"
  }
  assert {
    condition     = length([for r in aws_s3_bucket_lifecycle_configuration.photos.rule : r if r.id == "expire-photos"]) == 0
    error_message = "IT-AWS-011: no photo expiration rule"
  }
}

# IT-AWS-012 (365 days)
run "IT_AWS_012_expiry_rule_365" {
  command = plan

  variables {
    expiration_days = 365
  }

  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.photos.rule) == 2
    error_message = "IT-AWS-012: two rules"
  }
  assert {
    condition     = length([for r in aws_s3_bucket_lifecycle_configuration.photos.rule : r if r.id == "abort-incomplete-multipart"]) == 1
    error_message = "IT-AWS-012: multipart clean-up rule remains"
  }
  assert {
    condition = length([
      for r in aws_s3_bucket_lifecycle_configuration.photos.rule : r
      if r.id == "expire-photos" && r.status == "Enabled" && one(r.filter).prefix == "snapsort/" && one(r.expiration).days == 365
    ]) == 1
    error_message = "IT-AWS-012: expire-photos Enabled, prefix snapsort/, days 365"
  }
}

# IT-AWS-012 (1 day)
run "IT_AWS_012_expiry_rule_1" {
  command = plan

  variables {
    expiration_days = 1
  }

  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.photos.rule) == 2
    error_message = "IT-AWS-012: two rules"
  }
  assert {
    condition = length([
      for r in aws_s3_bucket_lifecycle_configuration.photos.rule : r
      if r.id == "expire-photos" && one(r.expiration).days == 1
    ]) == 1
    error_message = "IT-AWS-012: expire-photos days 1"
  }
}

# IT-AWS-013 (a) no email: no budget
run "IT_AWS_013_a_no_budget_without_email" {
  command = plan

  assert {
    condition     = length(aws_budgets_budget.monthly) == 0
    error_message = "IT-AWS-013(a): no budget"
  }
}

# IT-AWS-013 (b) email: budget with two notifications
run "IT_AWS_013_b_budget_with_email" {
  command = plan

  variables {
    budget_email = "alerts@example.com"
  }

  assert {
    condition     = length(aws_budgets_budget.monthly) == 1
    error_message = "IT-AWS-013(b): one budget"
  }
  assert {
    condition = (
      aws_budgets_budget.monthly[0].budget_type == "COST" &&
      aws_budgets_budget.monthly[0].time_unit == "MONTHLY" &&
      aws_budgets_budget.monthly[0].limit_unit == "USD" &&
      aws_budgets_budget.monthly[0].limit_amount == "5"
    )
    error_message = "IT-AWS-013(b): COST / MONTHLY / USD / 5"
  }
  assert {
    condition     = length(aws_budgets_budget.monthly[0].notification) == 2
    error_message = "IT-AWS-013(b): two notifications"
  }
  assert {
    condition = length([
      for n in aws_budgets_budget.monthly[0].notification : n
      if n.comparison_operator == "GREATER_THAN" && n.threshold == 80 && n.threshold_type == "PERCENTAGE"
      && n.notification_type == "ACTUAL" && n.subscriber_email_addresses == toset(["alerts@example.com"])
    ]) == 1
    error_message = "IT-AWS-013(b): 80% ACTUAL notification to the given email"
  }
  assert {
    condition = length([
      for n in aws_budgets_budget.monthly[0].notification : n
      if n.comparison_operator == "GREATER_THAN" && n.threshold == 100 && n.threshold_type == "PERCENTAGE"
      && n.notification_type == "FORECASTED" && n.subscriber_email_addresses == toset(["alerts@example.com"])
    ]) == 1
    error_message = "IT-AWS-013(b): 100% FORECASTED notification to the given email"
  }
}

# IT-AWS-013 (c) limit 20
run "IT_AWS_013_c_budget_limit_20" {
  command = plan

  variables {
    budget_email     = "alerts@example.com"
    budget_limit_usd = 20
  }

  assert {
    condition     = aws_budgets_budget.monthly[0].limit_amount == "20"
    error_message = "IT-AWS-013(c): limit_amount 20"
  }
}

# IT-AWS-019 (a) default
run "IT_AWS_019_a_force_destroy_default_false" {
  command = plan

  assert {
    condition     = aws_s3_bucket.photos.force_destroy == false
    error_message = "IT-AWS-019(a): force_destroy false by default"
  }
}

# IT-AWS-019 (b) opt in
run "IT_AWS_019_b_force_destroy_true" {
  command = plan

  variables {
    force_destroy = true
  }

  assert {
    condition     = aws_s3_bucket.photos.force_destroy == true
    error_message = "IT-AWS-019(b): force_destroy true when set"
  }
}

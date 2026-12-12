# Offline checks with a mocked AWS provider: `terraform test` needs no credentials.

mock_provider "aws" {
  override_during = plan

  mock_data "aws_partition" {
    defaults = { partition = "aws" }
  }
  # Mocked data sources return random strings; policy arguments need valid JSON.
  mock_data "aws_iam_policy_document" {
    defaults = { json = "{\"Version\":\"2012-10-17\",\"Statement\":[]}" }
  }
  mock_resource "aws_s3_bucket" {
    defaults = { id = "snapsort-test", arn = "arn:aws:s3:::snapsort-test" }
  }
}

variables {
  bucket_name = "snapsort-test"
}

# Spec: docs/tests/integration/aws-configuration-flow.md
# IT-AWS-001, 002, 003, 008, 011, 013(a) (extended in iam/bucket.tftest.hcl)
run "defaults" {
  command = plan

  assert {
    condition     = aws_cognito_identity_pool.guest.allow_unauthenticated_identities && !aws_cognito_identity_pool.guest.allow_classic_flow
    error_message = "guest access on, classic flow off"
  }
  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/snapsort/*"
    error_message = "guest may only write under the base prefix"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_upload.statement[0].actions == toset(["s3:PutObject"])
    error_message = "guest policy allows PutObject only"
  }
  assert {
    condition = (
      aws_s3_bucket_public_access_block.photos.block_public_acls && aws_s3_bucket_public_access_block.photos.block_public_policy &&
      aws_s3_bucket_public_access_block.photos.ignore_public_acls && aws_s3_bucket_public_access_block.photos.restrict_public_buckets
    )
    error_message = "all public access blocked"
  }
  assert {
    condition     = length(aws_budgets_budget.monthly) == 0
    error_message = "no budget without an email"
  }
  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.photos.rule) == 1
    error_message = "only the multipart clean-up rule by default"
  }
}

# IT-AWS-012, IT-AWS-013(b)
run "optional_budget_and_expiry" {
  command = plan

  variables {
    budget_email    = "alerts@example.com"
    expiration_days = 365
  }

  assert {
    condition     = length(aws_budgets_budget.monthly) == 1
    error_message = "budget created when an email is given"
  }
  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.photos.rule) == 2
    error_message = "expiry rule added"
  }
}

# IT-AWS-015
run "rejects_wildcard_prefix" {
  command = plan
  variables {
    base_prefix = "snap*"
  }
  expect_failures = [var.base_prefix]
}

# IT-AWS-015
run "rejects_dotdot_prefix" {
  command = plan
  variables {
    base_prefix = "a/../b"
  }
  expect_failures = [var.base_prefix]
}

# IT-AWS-004, IT-AWS-015
run "allows_nested_prefix" {
  command = plan
  variables {
    base_prefix = "team-a/photos"
  }
  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/team-a/photos/*"
    error_message = "nested prefix"
  }
}

# IT-AWS-016
run "rejects_bad_bucket" {
  command = plan
  variables {
    bucket_name = "Snap_Sort"
  }
  expect_failures = [var.bucket_name]
}

# IT-AWS-017
run "rejects_bad_region" {
  command = plan
  variables {
    aws_region = "tokyo"
  }
  expect_failures = [var.aws_region]
}

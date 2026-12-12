# Integration test: the four outputs for the app's settings screen.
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
  mock_resource "aws_cognito_identity_pool" {
    defaults = { id = "us-east-1:123e4567-e89b-12d3-a456-426614174000" }
  }
  mock_resource "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::123456789012:role/snapsort-guest-role" }
  }
}

variables {
  bucket_name      = "snapsort-test"
  aws_region       = "us-east-1"
  base_prefix      = "team-a/photos"
  expiration_days  = 0
  budget_email     = ""
  budget_limit_usd = 5
  force_destroy    = false
}

# IT-AWS-018
run "IT_AWS_018_outputs_match_settings_screen" {
  command = plan

  assert {
    condition     = output.aws_region == "us-east-1"
    error_message = "IT-AWS-018: aws_region output"
  }
  assert {
    condition     = output.bucket == aws_s3_bucket.photos.id && output.bucket == "snapsort-test"
    error_message = "IT-AWS-018: bucket output"
  }
  assert {
    condition     = output.base_prefix == "team-a/photos"
    error_message = "IT-AWS-018: base_prefix output"
  }
  assert {
    condition     = output.identity_pool_id == aws_cognito_identity_pool.guest.id
    error_message = "IT-AWS-018: identity_pool_id output"
  }
  assert {
    condition     = output.guest_role_arn == aws_iam_role.guest.arn
    error_message = "IT-AWS-018: guest_role_arn output"
  }

  # The four values satisfy the app's input rules.
  assert {
    condition     = can(regex("^[a-z]{2}(-[a-z]+)+-\\d$", output.aws_region))
    error_message = "IT-AWS-018: region format"
  }
  assert {
    condition     = can(regex("^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$", output.bucket))
    error_message = "IT-AWS-018: bucket name format"
  }
  assert {
    condition     = can(regex("^[A-Za-z0-9!_.'()/-]{1,200}$", output.base_prefix)) && !startswith(output.base_prefix, "/") && !endswith(output.base_prefix, "/")
    error_message = "IT-AWS-018: base_prefix format"
  }
  assert {
    condition     = can(regex("^[a-z]{2}(-[a-z]+)+-\\d:[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$", output.identity_pool_id))
    error_message = "IT-AWS-018: identity pool id is {region}:{UUID}"
  }
  assert {
    condition     = startswith(output.identity_pool_id, "${output.aws_region}:")
    error_message = "IT-AWS-018: identity pool region matches aws_region"
  }
}

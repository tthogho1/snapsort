# Integration tests: input variable validation boundaries.
# Spec: docs/tests/integration/aws-configuration-flow.md
# (The existing rejects_* / allows_nested_prefix runs live in config.tftest.hcl.)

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

# ------------------------------------------------------------ IT-AWS-014 expiration_days

run "IT_AWS_014_rejects_negative_days" {
  command = plan
  variables {
    expiration_days = -1
  }
  expect_failures = [var.expiration_days]
}

run "IT_AWS_014_rejects_fractional_days" {
  command = plan
  variables {
    expiration_days = 1.5
  }
  expect_failures = [var.expiration_days]
}

run "IT_AWS_014_allows_zero_days" {
  command = plan
  variables {
    expiration_days = 0
  }
  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.photos.rule) == 1
    error_message = "IT-AWS-014: 0 is accepted and adds no expiry rule"
  }
}

run "IT_AWS_014_allows_one_day" {
  command = plan
  variables {
    expiration_days = 1
  }
  assert {
    condition     = length(aws_s3_bucket_lifecycle_configuration.photos.rule) == 2
    error_message = "IT-AWS-014: 1 is accepted and adds the expiry rule"
  }
}

# ------------------------------------------------------------ IT-AWS-015 base_prefix
# Existing: rejects_wildcard_prefix (snap*), rejects_dotdot_prefix (a/../b), allows_nested_prefix (team-a/photos).

run "IT_AWS_015_rejects_leading_slash" {
  command = plan
  variables {
    base_prefix = "/snapsort"
  }
  expect_failures = [var.base_prefix]
}

run "IT_AWS_015_rejects_trailing_slash" {
  command = plan
  variables {
    base_prefix = "snapsort/"
  }
  expect_failures = [var.base_prefix]
}

run "IT_AWS_015_rejects_double_slash" {
  command = plan
  variables {
    base_prefix = "a//b"
  }
  expect_failures = [var.base_prefix]
}

run "IT_AWS_015_rejects_empty" {
  command = plan
  variables {
    base_prefix = ""
  }
  expect_failures = [var.base_prefix]
}

run "IT_AWS_015_rejects_201_chars" {
  command = plan
  variables {
    base_prefix = format("%0201d", 0)
  }
  expect_failures = [var.base_prefix]
}

run "IT_AWS_015_rejects_non_ascii" {
  command = plan
  variables {
    base_prefix = "日本語"
  }
  expect_failures = [var.base_prefix]
}

run "IT_AWS_015_allows_single_char" {
  command = plan
  variables {
    base_prefix = "a"
  }
  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/a/*"
    error_message = "IT-AWS-015: single char prefix"
  }
}

run "IT_AWS_015_allows_200_chars" {
  command = plan
  variables {
    base_prefix = format("%0200d", 0)
  }
  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/${format("%0200d", 0)}/*"
    error_message = "IT-AWS-015: 200 char prefix"
  }
}

run "IT_AWS_015_allows_all_symbols" {
  command = plan
  variables {
    base_prefix = "AZaz09!_.'()/-x"
  }
  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/AZaz09!_.'()/-x/*"
    error_message = "IT-AWS-015: every allowed character"
  }
}

# '..' is rejected only as a whole path segment: 'a..b' is allowed.
run "IT_AWS_015_allows_dots_inside_segment" {
  command = plan
  variables {
    base_prefix = "a..b"
  }
  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/a..b/*"
    error_message = "IT-AWS-015: a..b allowed"
  }
}

# ------------------------------------------------------------ IT-AWS-016 bucket_name
# Existing: rejects_bad_bucket (Snap_Sort).

run "IT_AWS_016_rejects_too_short" {
  command = plan
  variables {
    bucket_name = "ab"
  }
  expect_failures = [var.bucket_name]
}

run "IT_AWS_016_rejects_64_chars" {
  command = plan
  variables {
    bucket_name = format("%064d", 0)
  }
  expect_failures = [var.bucket_name]
}

run "IT_AWS_016_rejects_double_dot" {
  command = plan
  variables {
    bucket_name = "a..b"
  }
  expect_failures = [var.bucket_name]
}

run "IT_AWS_016_rejects_leading_hyphen" {
  command = plan
  variables {
    bucket_name = "-abc"
  }
  expect_failures = [var.bucket_name]
}

run "IT_AWS_016_rejects_trailing_hyphen" {
  command = plan
  variables {
    bucket_name = "abc-"
  }
  expect_failures = [var.bucket_name]
}

run "IT_AWS_016_rejects_empty" {
  command = plan
  variables {
    bucket_name = ""
  }
  expect_failures = [var.bucket_name]
}

run "IT_AWS_016_allows_min_3_chars" {
  command = plan
  variables {
    bucket_name = "abc"
  }
  assert {
    condition     = aws_s3_bucket.photos.bucket == "abc"
    error_message = "IT-AWS-016: abc accepted"
  }
}

run "IT_AWS_016_allows_63_chars" {
  command = plan
  variables {
    bucket_name = format("%063d", 0)
  }
  assert {
    condition     = length(aws_s3_bucket.photos.bucket) == 63
    error_message = "IT-AWS-016: 63 chars accepted"
  }
}

run "IT_AWS_016_allows_dots_and_hyphens" {
  command = plan
  variables {
    bucket_name = "my.photos-1"
  }
  assert {
    condition     = aws_s3_bucket.photos.bucket == "my.photos-1"
    error_message = "IT-AWS-016: my.photos-1 accepted"
  }
}

# DISCREPANCY RECORD: the app rejects IP-address-shaped names, but variables.tf has no such
# check, so Terraform currently ACCEPTS 192.168.0.1. This run records the current behaviour.
# If variables.tf later rejects it, change this run to expect_failures = [var.bucket_name].
run "IT_AWS_016_records_ip_address_name_currently_accepted" {
  command = plan
  variables {
    bucket_name = "192.168.0.1"
  }
  assert {
    condition     = aws_s3_bucket.photos.bucket == "192.168.0.1"
    error_message = "IT-AWS-016: IP-form name is currently accepted by Terraform (app rejects it)"
  }
}

# ------------------------------------------------------------ IT-AWS-017 aws_region
# Existing: rejects_bad_region (tokyo).

run "IT_AWS_017_rejects_uppercase" {
  command = plan
  variables {
    aws_region = "AP-NORTHEAST-1"
  }
  expect_failures = [var.aws_region]
}

run "IT_AWS_017_rejects_missing_number" {
  command = plan
  variables {
    aws_region = "ap-northeast"
  }
  expect_failures = [var.aws_region]
}

run "IT_AWS_017_rejects_empty" {
  command = plan
  variables {
    aws_region = ""
  }
  expect_failures = [var.aws_region]
}

run "IT_AWS_017_allows_us_east_1" {
  command = plan
  variables {
    aws_region = "us-east-1"
  }
  assert {
    condition     = output.aws_region == "us-east-1"
    error_message = "IT-AWS-017: us-east-1 accepted"
  }
}

run "IT_AWS_017_allows_ap_southeast_2" {
  command = plan
  variables {
    aws_region = "ap-southeast-2"
  }
  assert {
    condition     = output.aws_region == "ap-southeast-2"
    error_message = "IT-AWS-017: ap-southeast-2 accepted"
  }
}

run "IT_AWS_017_allows_us_gov_west_1" {
  command = plan
  variables {
    aws_region = "us-gov-west-1"
  }
  assert {
    condition     = output.aws_region == "us-gov-west-1"
    error_message = "IT-AWS-017: us-gov-west-1 accepted"
  }
}

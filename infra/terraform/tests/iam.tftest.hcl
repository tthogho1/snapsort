# Integration tests: guest IAM policy, trust policy, identity pool and role attachment.
# Spec: docs/tests/integration/aws-configuration-flow.md
# The mocked provider returns fixed JSON for policy documents, so the data-source
# arguments (statement actions / resources / principals / condition) are asserted instead.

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
  # Fixed ids so the trust conditions and role attachment are known at plan time.
  mock_resource "aws_cognito_identity_pool" {
    defaults = { id = "ap-northeast-1:123e4567-e89b-12d3-a456-426614174000" }
  }
  mock_resource "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::123456789012:role/snapsort-guest-role" }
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

# IT-AWS-001
run "IT_AWS_001_guest_allowed_classic_flow_off" {
  command = plan

  assert {
    condition     = aws_cognito_identity_pool.guest.allow_unauthenticated_identities == true
    error_message = "IT-AWS-001: unauthenticated identities must be allowed"
  }
  assert {
    condition     = aws_cognito_identity_pool.guest.allow_classic_flow == false
    error_message = "IT-AWS-001: classic flow must be disabled"
  }
}

# IT-AWS-002
run "IT_AWS_002_guest_policy_putobject_only" {
  command = plan

  assert {
    condition     = length(data.aws_iam_policy_document.guest_upload.statement) == 1
    error_message = "IT-AWS-002: exactly one statement"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_upload.statement[0].effect == "Allow"
    error_message = "IT-AWS-002: effect must be Allow"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_upload.statement[0].actions == toset(["s3:PutObject"])
    error_message = "IT-AWS-002: actions must be exactly s3:PutObject"
  }
  # The only policy attached to the role is the inline guest_upload one.
  assert {
    condition     = aws_iam_role_policy.guest_upload.name == "snapsort-put-object"
    error_message = "IT-AWS-002: inline policy name"
  }
}

# IT-AWS-003
run "IT_AWS_003_guest_policy_resource_default" {
  command = plan

  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/snapsort/*"
    error_message = "IT-AWS-003: upload_arn"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_upload.statement[0].resources == toset(["arn:aws:s3:::snapsort-test/snapsort/*"])
    error_message = "IT-AWS-003: resources must be only the base-prefix ARN (no bucket ARN, no bucket-wide /*)"
  }
}

# IT-AWS-003 (partition follows)
run "IT_AWS_003_partition_follows" {
  command = plan

  override_data {
    target = data.aws_partition.current
    values = { partition = "aws-us-gov" }
  }

  assert {
    condition     = local.upload_arn == "arn:aws-us-gov:s3:::snapsort-test/snapsort/*"
    error_message = "IT-AWS-003: ARN prefix must follow the partition"
  }
}

# IT-AWS-004
run "IT_AWS_004_policy_follows_base_prefix" {
  command = plan

  variables {
    base_prefix     = "team-a/photos"
    expiration_days = 30
  }

  assert {
    condition     = local.upload_arn == "arn:aws:s3:::snapsort-test/team-a/photos/*"
    error_message = "IT-AWS-004: upload_arn"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_upload.statement[0].resources == toset(["arn:aws:s3:::snapsort-test/team-a/photos/*"])
    error_message = "IT-AWS-004: policy resources follow base_prefix"
  }
  assert {
    condition     = strcontains(aws_iam_role.guest.description, "team-a/photos/")
    error_message = "IT-AWS-004: role description mentions the prefix"
  }
  assert {
    condition     = length([for r in aws_s3_bucket_lifecycle_configuration.photos.rule : r if r.id == "expire-photos" && r.filter[0].prefix == "team-a/photos/"]) == 1
    error_message = "IT-AWS-004: expire rule prefix follows base_prefix"
  }
  assert {
    condition     = output.base_prefix == "team-a/photos"
    error_message = "IT-AWS-004: output base_prefix"
  }
}

# IT-AWS-005
run "IT_AWS_005_trust_principal_and_action" {
  command = plan

  assert {
    condition     = length(data.aws_iam_policy_document.guest_trust.statement) == 1
    error_message = "IT-AWS-005: exactly one statement"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_trust.statement[0].effect == "Allow"
    error_message = "IT-AWS-005: effect must be Allow"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_trust.statement[0].actions == toset(["sts:AssumeRoleWithWebIdentity"])
    error_message = "IT-AWS-005: action must be AssumeRoleWithWebIdentity only"
  }
  assert {
    condition     = length(data.aws_iam_policy_document.guest_trust.statement[0].principals) == 1
    error_message = "IT-AWS-005: exactly one principal block"
  }
  assert {
    condition     = one(data.aws_iam_policy_document.guest_trust.statement[0].principals).type == "Federated"
    error_message = "IT-AWS-005: principal type Federated"
  }
  assert {
    condition     = one(data.aws_iam_policy_document.guest_trust.statement[0].principals).identifiers == toset(["cognito-identity.amazonaws.com"])
    error_message = "IT-AWS-005: principal identifier is Cognito identity only"
  }
}

# IT-AWS-006
run "IT_AWS_006_trust_conditions" {
  command = plan

  assert {
    condition     = length(data.aws_iam_policy_document.guest_trust.statement[0].condition) == 2
    error_message = "IT-AWS-006: exactly two conditions"
  }
  assert {
    condition = length([
      for c in data.aws_iam_policy_document.guest_trust.statement[0].condition : c
      if c.test == "StringEquals" && c.variable == "cognito-identity.amazonaws.com:aud" && tolist(c.values) == tolist([aws_cognito_identity_pool.guest.id])
    ]) == 1
    error_message = "IT-AWS-006: aud must equal this identity pool id"
  }
  assert {
    condition = length([
      for c in data.aws_iam_policy_document.guest_trust.statement[0].condition : c
      if c.test == "ForAnyValue:StringLike" && c.variable == "cognito-identity.amazonaws.com:amr" && tolist(c.values) == tolist(["unauthenticated"])
    ]) == 1
    error_message = "IT-AWS-006: amr must be unauthenticated only"
  }
}

# IT-AWS-007
run "IT_AWS_007_roles_attachment_unauthenticated_only" {
  command = plan

  assert {
    condition     = aws_cognito_identity_pool_roles_attachment.guest.identity_pool_id == aws_cognito_identity_pool.guest.id
    error_message = "IT-AWS-007: attachment targets the identity pool"
  }
  assert {
    condition     = keys(aws_cognito_identity_pool_roles_attachment.guest.roles) == tolist(["unauthenticated"])
    error_message = "IT-AWS-007: only the unauthenticated key"
  }
  assert {
    condition     = aws_cognito_identity_pool_roles_attachment.guest.roles["unauthenticated"] == aws_iam_role.guest.arn
    error_message = "IT-AWS-007: unauthenticated role is the guest role"
  }
  assert {
    condition     = length(aws_cognito_identity_pool_roles_attachment.guest.role_mapping) == 0
    error_message = "IT-AWS-007: no role_mapping rules"
  }
}

# IT-AWS-020 (a) default
run "IT_AWS_020_trust_independent_default" {
  command = plan

  assert {
    condition     = one(data.aws_iam_policy_document.guest_trust.statement[0].principals).identifiers == toset(["cognito-identity.amazonaws.com"])
    error_message = "IT-AWS-020(a): principals"
  }
  assert {
    condition     = length(data.aws_iam_policy_document.guest_trust.statement[0].condition) == 2
    error_message = "IT-AWS-020(a): conditions"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_upload.statement[0].resources == toset(["arn:aws:s3:::snapsort-test/snapsort/*"])
    error_message = "IT-AWS-020(a): resources"
  }
}

# IT-AWS-020 (b) changed base_prefix: trust unchanged, only resources differ
run "IT_AWS_020_trust_independent_changed_prefix" {
  command = plan

  variables {
    base_prefix = "team-a/photos"
  }

  assert {
    condition     = one(data.aws_iam_policy_document.guest_trust.statement[0].principals).identifiers == toset(["cognito-identity.amazonaws.com"])
    error_message = "IT-AWS-020(b): principals unchanged"
  }
  assert {
    condition = length([
      for c in data.aws_iam_policy_document.guest_trust.statement[0].condition : c
      if c.test == "StringEquals" && c.variable == "cognito-identity.amazonaws.com:aud" && tolist(c.values) == tolist([aws_cognito_identity_pool.guest.id])
    ]) == 1
    error_message = "IT-AWS-020(b): aud condition unchanged"
  }
  assert {
    condition = length([
      for c in data.aws_iam_policy_document.guest_trust.statement[0].condition : c
      if c.test == "ForAnyValue:StringLike" && c.variable == "cognito-identity.amazonaws.com:amr" && tolist(c.values) == tolist(["unauthenticated"])
    ]) == 1
    error_message = "IT-AWS-020(b): amr condition unchanged"
  }
  assert {
    condition     = data.aws_iam_policy_document.guest_upload.statement[0].resources == toset(["arn:aws:s3:::snapsort-test/team-a/photos/*"])
    error_message = "IT-AWS-020(b): resources differ"
  }
}

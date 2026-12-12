# The four values to enter on the app's settings screen (設定 → S3 の送信先).

output "aws_region" {
  description = "「AWS リージョン」"
  value       = var.aws_region
}

output "bucket" {
  description = "「バケット名」"
  value       = aws_s3_bucket.photos.id
}

output "base_prefix" {
  description = "「ベースフォルダ」"
  value       = var.base_prefix
}

output "identity_pool_id" {
  description = "「Cognito ID プール ID」"
  value       = aws_cognito_identity_pool.guest.id
}

output "guest_role_arn" {
  description = "Role the app's guests receive (for reference)."
  value       = aws_iam_role.guest.arn
}

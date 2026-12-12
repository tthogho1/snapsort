variable "aws_region" {
  description = "Region for the bucket and the identity pool. Enter the same value as 「AWS リージョン」 in the app."
  type        = string
  default     = "ap-northeast-1"

  validation {
    condition     = can(regex("^[a-z]{2}(-[a-z]+)+-\\d$", var.aws_region))
    error_message = "aws_region must look like ap-northeast-1."
  }
}

variable "bucket_name" {
  description = "S3 bucket name (globally unique). Same rules as the app's settings screen."
  type        = string

  validation {
    condition = (
      length(var.bucket_name) >= 3 && length(var.bucket_name) <= 63 &&
      can(regex("^[a-z0-9][a-z0-9.-]*[a-z0-9]$", var.bucket_name)) &&
      !strcontains(var.bucket_name, "..")
    )
    error_message = "bucket_name: 3-63 characters, lowercase letters, digits, '.' and '-', starting and ending with a letter or digit, no '..'."
  }
}

variable "base_prefix" {
  description = "Folder in the bucket the app writes to ({base_prefix}/{label}/...). The guest role may only write here."
  type        = string
  default     = "snapsort"

  validation {
    condition = (
      length(var.base_prefix) >= 1 && length(var.base_prefix) <= 200 &&
      # Same characters as the app, except '*': in an IAM resource ARN it is a wildcard and would widen access.
      can(regex("^[A-Za-z0-9!_.'()/-]+$", var.base_prefix)) &&
      !startswith(var.base_prefix, "/") && !endswith(var.base_prefix, "/") &&
      !strcontains(var.base_prefix, "//") &&
      !contains(split("/", var.base_prefix), "..")
    )
    error_message = "base_prefix: 1-200 characters of A-Z a-z 0-9 ! _ . ' ( ) / -, no leading or trailing '/', no '//', no '..' folder, no '*'."
  }
}

variable "expiration_days" {
  description = "Delete photos this many days after upload (lifecycle rule). 0 keeps them forever."
  type        = number
  default     = 0

  validation {
    condition     = var.expiration_days >= 0 && floor(var.expiration_days) == var.expiration_days
    error_message = "expiration_days must be a whole number, 0 or more."
  }
}

variable "budget_email" {
  description = "Email for the monthly AWS cost alert. Empty creates no budget."
  type        = string
  default     = ""
}

variable "budget_limit_usd" {
  description = "Monthly cost in USD for the alert (whole account). Alerts at 80% actual and 100% forecast."
  type        = number
  default     = 5
}

variable "force_destroy" {
  description = "Allow `terraform destroy` to delete the bucket even when it holds photos. Keep false except for test buckets."
  type        = bool
  default     = false
}

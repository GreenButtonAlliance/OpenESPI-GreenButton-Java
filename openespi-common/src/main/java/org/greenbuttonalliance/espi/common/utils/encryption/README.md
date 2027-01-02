# Field Encryption for OpenESPI

This package provides transparent field-level encryption for sensitive data in OpenESPI entities using JPA AttributeConverter.

## Encrypted Fields

### ApplicationInformationEntity
- `clientSecret` - OAuth2 client secret for third-party applications
- `registrationAccessToken` - Dynamic client registration access token

### AuthorizationEntity  
- `accessToken` - OAuth2 access token for API access
- `refreshToken` - OAuth2 refresh token for token renewal
- `code` - OAuth2 authorization code (temporary)

## Security Features

- **AES-256-GCM encryption** - Industry standard with authenticated encryption
- **Random IV per field** - Each field value gets unique initialization vector
- **Base64 encoding** - Safe storage in database text columns
- **Automatic conversion** - Transparent to application code via JPA converters

## Setup Instructions

### 1. Generate Encryption Key

```bash
# Generate a 256-bit (32 byte) AES key
openssl rand -base64 32
```

### 2. Set Environment Variable

```bash
# In production environment
export ESPI_FIELD_ENCRYPTION_KEY="your-base64-encoded-key-here"

# Or in application.yml
espi:
  field:
    encryption:
      key: ${ESPI_FIELD_ENCRYPTION_KEY}
```

### 3. Key Management Best Practices

**Production Deployment:**
- Store encryption key in secure key management system (AWS KMS, HashiCorp Vault, etc.)
- Never commit keys to version control
- Use different keys for different environments
- Implement key rotation procedures
- Backup encrypted data before key changes

**Development/Testing:**
- Use test keys only
- Generate fresh keys for each environment
- Document key locations for team access

### 4. Database Migration

When enabling encryption on existing data:

```sql
-- Before: Plaintext data
SELECT client_secret FROM application_information WHERE id = 1;
-- Returns: "plain-secret-123"

-- After: Encrypted data  
SELECT client_secret FROM application_information WHERE id = 1;
-- Returns: "AQIDBAUGBwgJCgsMDQ4PEBESExQV...encrypted-base64-data..."
```

**Migration Steps:**
1. Encrypt the existing plaintext values outside the application: once a key is set, a plaintext value cannot be
   read (#455)
2. Deploy the application with the key
3. Verify all sensitive data is properly encrypted
4. Test decryption by reading entities through JPA

## Error Handling

### Missing Key
- With no key set, the converter stores and reads every value as plaintext and logs a warning each time. The Third
  Party relies on this: it has no key by design (#453).
- The Data Custodian does not start without a valid key: `ApplicationInformationSettings` refuses a missing key, a
  key that is not canonical Base64 of 32 bytes, and, outside the dev profiles, the published dev key.

### Unusable Key
- A key that is set but is not Base64 of 32 bytes makes a write or a read throw an `IllegalStateException` that names
  `espi.field.encryption.key` and `ESPI_FIELD_ENCRYPTION_KEY`, so nothing is stored in plaintext and no stored value
  is returned.

### Encryption Failure
- Throws an `IllegalStateException` with a fixed message. Neither the plaintext nor the cause is carried, and the log
  line holds the exception's class name only.

### Decryption Failure
- With a key set, a stored value that the key cannot decrypt makes the read fail (#455): an `IllegalStateException`
  with a fixed message, without the stored value or the cause; the log line holds the exception's class name only.
  The causes are another key, damaged data, or a value stored as plaintext. The stored text is never returned.
- The whole entity cannot be read then, and neither can a list that holds it.
- At startup the Data Custodian reads a few stored client secrets and registration access tokens
  (`StoredSecretsCheck`) and does not start when there are some and its key reads none of them.

### Key Rotation
The converter holds one key, so there is no rotation in the code. Values stored under another key fail to decrypt
(see above): decrypt and re-encrypt them outside the application before the key is changed.

## Monitoring

Watch the application log for these lines from `FieldEncryptionConverter`:
- `Field encryption initialized with AES-256-GCM` (INFO): the key is in use.
- `ESPI_FIELD_ENCRYPTION_KEY environment variable not set. Field encryption disabled.` (ERROR): no key.
- `Invalid encryption key length: ...` or `Failed to initialize encryption key: it is not valid Base64` (ERROR): an
  unusable key.
- `Encryption key not available. Storing field value in plaintext (SECURITY RISK)` and
  `Encryption key not available. Reading field value as plaintext` (WARN): no key, on each use.
- `A field could not be encrypted (<exception class>)` (ERROR): the write failed.
- `A stored field could not be decrypted (<exception class>)` (ERROR): the read failed.

## Performance Impact

- **Encryption overhead:** ~1-2ms per field
- **Storage overhead:** ~33% increase in field size (Base64 + IV + auth tag)
- **Memory impact:** Minimal - encryption is on-demand
- **Database impact:** Larger column sizes for encrypted fields

## Security Considerations

- Encrypted fields cannot be used in SQL WHERE clauses for searching
- Database backups contain encrypted data but require encryption key
- Application logs should never contain decrypted sensitive values
- Consider implementing field-level access controls in application logic

## Testing

```java
@Test
public void testFieldEncryption() {
    ApplicationInformationEntity app = new ApplicationInformationEntity();
    app.setClientSecret("test-secret-123");
    
    // Save to database - triggers encryption
    applicationRepository.save(app);
    
    // Read from database - triggers decryption  
    ApplicationInformationEntity retrieved = applicationRepository.findById(app.getId()).get();
    assertEquals("test-secret-123", retrieved.getClientSecret());
}
```
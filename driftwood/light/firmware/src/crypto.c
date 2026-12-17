/*
 * Frame MAC with the per-device key K_dev (P2.1, P2.2).
 *
 * The key is a persistent PSA key (HMAC-SHA256, 256 bits) in TF-M internal
 * trusted storage, created at the factory without the EXPORT usage flag: the
 * non-secure application can use it but can never read it.
 */
#include <errno.h>
#include <string.h>

#include <psa/crypto.h>
#include <zephyr/logging/log.h>

#include "app.h"

LOG_MODULE_REGISTER(ol_crypto, CONFIG_OL_LOG_LEVEL);

#define OL_KEY_ID ((psa_key_id_t)CONFIG_OL_KEY_ID)

int crypto_init(void)
{
	psa_status_t s = psa_crypto_init();

	if (s != PSA_SUCCESS) {
		LOG_ERR("psa_crypto_init: %d", (int)s);
		return -EIO;
	}
	return 0;
}

bool crypto_has_key(void)
{
	psa_key_attributes_t attr = PSA_KEY_ATTRIBUTES_INIT;
	psa_status_t s = psa_get_key_attributes(OL_KEY_ID, &attr);

	psa_reset_key_attributes(&attr);
	return s == PSA_SUCCESS;
}

int crypto_mac(void *ctx, const uint8_t label[6], const uint8_t did[OL_DID_LEN], uint32_t seq, const uint8_t *body,
	       size_t body_len, uint8_t mac[OL_MAC_LEN])
{
	psa_mac_operation_t op = PSA_MAC_OPERATION_INIT;
	uint8_t full[PSA_HASH_LENGTH(PSA_ALG_SHA_256)];
	uint8_t seq_be[4] = {(uint8_t)(seq >> 24), (uint8_t)(seq >> 16), (uint8_t)(seq >> 8), (uint8_t)seq};
	size_t n = 0;
	psa_status_t s;

	ARG_UNUSED(ctx);
	s = psa_mac_sign_setup(&op, OL_KEY_ID, PSA_ALG_HMAC(PSA_ALG_SHA_256));
	if (s == PSA_SUCCESS) {
		s = psa_mac_update(&op, label, 6);
	}
	if (s == PSA_SUCCESS) {
		s = psa_mac_update(&op, did, OL_DID_LEN);
	}
	if (s == PSA_SUCCESS) {
		s = psa_mac_update(&op, seq_be, sizeof(seq_be));
	}
	if (s == PSA_SUCCESS) {
		s = psa_mac_update(&op, body, body_len);
	}
	if (s == PSA_SUCCESS) {
		s = psa_mac_sign_finish(&op, full, sizeof(full), &n);
	}
	if (s != PSA_SUCCESS || n < OL_MAC_LEN) {
		psa_mac_abort(&op);
		LOG_ERR("mac: %d", (int)s);
		return -EIO;
	}
	memcpy(mac, full, OL_MAC_LEN);
	memset(full, 0, sizeof(full));
	return 0;
}

int crypto_random(void *buf, size_t len)
{
	return psa_generate_random(buf, len) == PSA_SUCCESS ? 0 : -EIO;
}

#if defined(CONFIG_OL_FACTORY_SHELL)
int crypto_import_key(const uint8_t key[32])
{
	psa_key_attributes_t a = PSA_KEY_ATTRIBUTES_INIT;
	psa_key_id_t id = 0;
	psa_status_t s;

	(void)psa_destroy_key(OL_KEY_ID); /* re-provisioning replaces the key */
	psa_set_key_id(&a, OL_KEY_ID);
	psa_set_key_lifetime(&a, PSA_KEY_LIFETIME_PERSISTENT);
	/* Sign and verify only. No PSA_KEY_USAGE_EXPORT: the key cannot be read back. */
	psa_set_key_usage_flags(&a, PSA_KEY_USAGE_SIGN_MESSAGE | PSA_KEY_USAGE_VERIFY_MESSAGE);
	psa_set_key_algorithm(&a, PSA_ALG_HMAC(PSA_ALG_SHA_256));
	psa_set_key_type(&a, PSA_KEY_TYPE_HMAC);
	psa_set_key_bits(&a, 256);
	s = psa_import_key(&a, key, 32, &id);
	psa_reset_key_attributes(&a);
	return s == PSA_SUCCESS ? 0 : -EIO;
}
#endif

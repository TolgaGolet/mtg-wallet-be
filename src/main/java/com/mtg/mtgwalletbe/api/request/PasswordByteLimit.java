package com.mtg.mtgwalletbe.api.request;

import com.mtg.mtgwalletbe.security.config.NfcPasswordEncoder;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import static com.mtg.mtgwalletbe.entity.WalletUser.PASSWORD_MAX_BYTES;

/** For new passwords: bcrypt takes at most 72 bytes, and a character outside ASCII needs 2 to 4 of them. */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = PasswordByteLimit.Validator.class)
public @interface PasswordByteLimit {
    String message() default "must be at most " + PASSWORD_MAX_BYTES + " bytes long";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<PasswordByteLimit, String> {
        @Override
        public boolean isValid(String value, ConstraintValidatorContext context) {
            return value == null || NfcPasswordEncoder.byteLength(value) <= PASSWORD_MAX_BYTES;
        }
    }
}

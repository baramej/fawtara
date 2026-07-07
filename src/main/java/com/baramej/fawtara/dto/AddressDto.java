package com.baramej.fawtara.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/**
 * Postal address structure.
 * Used for Seller (IBG-05), Buyer (IBG-08), and Delivery (IBG-15).
 */
@Data
public class AddressDto {

    /**
     * IBT-035 / IBT-050 / IBT-075
     * Main address line. MANDATORY for Seller and Buyer.
     */
    @NotBlank(message = "Address line 1 is required")
    private String addressLine1;

    /**
     * IBT-036 / IBT-051 / IBT-076
     * Additional address line. Optional.
     */
    private String addressLine2;

    /**
     * IBT-162 / IBT-163 / IBT-165
     * Third address line. Optional.
     */
    private String addressLine3;

    /**
     * IBT-037 / IBT-052 / IBT-077
     * City name. MANDATORY for Seller and Buyer.
     */
    @NotBlank(message = "City is required")
    private String city;

    /**
     * IBT-038 / IBT-053 / IBT-078
     * Post code. MANDATORY for Seller and Buyer.
     */
    @NotBlank(message = "Post code is required")
    private String postCode;

    /**
     * IBT-039 / IBT-054
     * Country subdivision (region, governorate). Optional.
     */
    private String countrySubdivision;

    /**
     * IBT-040 / IBT-055 / IBT-080
     * ISO 3166-1 alpha-2 country code. MANDATORY.
     * Always 'OM' for Oman domestic invoices.
     */
    @NotBlank(message = "Country code is required")
    @Size(min = 2, max = 2, message = "Country code must be exactly 2 characters")
    private String countryCode;
}
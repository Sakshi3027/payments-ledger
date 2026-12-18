package io.github.sakshi3027.ledger.account;

public enum AccountType {
    /** a customer's money, can never go below zero */
    CUSTOMER,
    /** the ledger's own side of the books (bank settlement, fees), may go negative */
    SYSTEM
}

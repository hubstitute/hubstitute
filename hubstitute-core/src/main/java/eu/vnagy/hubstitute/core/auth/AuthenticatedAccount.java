package eu.vnagy.hubstitute.core.auth;

/** The principal of an authenticated request. */
public record AuthenticatedAccount(long id, String login, boolean siteAdmin) {}

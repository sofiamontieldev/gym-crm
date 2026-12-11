Feature: Trainee login

  @post_login
  Scenario: A registered trainee can log in and access their profile
    Given a registered trainee named Luz Castro
    When the trainee logs in with the credentials from registration
    Then the trainee receives a token that grants access to their profile

  @post_login
  Scenario: An incorrect password is rejected
    Given a registered trainee named Diego Morales
    When the trainee logs in with an incorrect password
    Then the sign-in is rejected

  @post_login
  Scenario: Three failed sign-ins temporarily block the correct password
    Given a registered trainee named Ana Rojas
    And the trainee has made 3 unsuccessful sign-in attempts
    When the trainee logs in with the credentials from registration
    Then the sign-in is rejected

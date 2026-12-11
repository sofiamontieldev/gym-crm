Feature: Trainee profile and session access

  @get_trainee_profile
  Scenario: A signed-in trainee can view their own profile
    Given a registered trainee named Luz Castro
    And the trainee is signed in
    When the trainee requests their own profile
    Then the profile shows the trainee's name and active status

  @get_trainee_profile
  Scenario: A profile request requires a token
    Given a registered trainee named Luz Castro
    When the profile is requested without a token
    Then sign-in is required to view the profile

  @get_trainee_profile
  Scenario: A signed-in trainee cannot view another trainee's profile
    Given a registered trainee named Luz Castro
    And another registered trainee named Diego Morales
    And the trainee is signed in
    When the signed-in trainee requests the other trainee's profile
    Then access to the other trainee's profile is denied

  @post_logout
  Scenario: Logging out invalidates the current token
    Given a registered trainee named Diego Morales
    And the trainee is signed in
    When the trainee logs out
    Then logout succeeds
    And the token issued before logout is rejected

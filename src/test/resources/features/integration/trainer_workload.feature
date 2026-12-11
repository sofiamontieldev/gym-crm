Feature: Trainer workload across CRM and Reports

  @get_trainer_workload
  Scenario: Deleting one trainee removes only that trainee's training minutes
    Given a registered trainer named Ana Rojas
    And a signed-in trainee named Luz Castro
    And another signed-in trainee named Diego Morales
    When the first trainee books a 60-minute session named "Morning strength session"
    Then the reported workload is 60 minutes and 1.00 hours
    When the second trainee books a 45-minute session named "Evening strength session" in the same month
    Then the reported workload is 105 minutes and 1.75 hours
    When the second trainee deletes their own account
    Then the reported workload is 60 minutes and 1.00 hours
    And the first trainee still has only their original session in the agenda

  @get_trainer_workload
  Scenario: Requesting the workload of an unknown trainer returns not found
    Given a signed-in trainee named Luz Castro
    When the trainee requests the workload of an unknown trainer
    Then CRM reports that no workload was found for the trainer

  @get_trainer_workload
  Scenario: Requesting a workload while Reports is unavailable returns service unavailable
    Given a registered trainer named Ana Rojas
    And a signed-in trainee named Luz Castro
    And the trainer already has a reported 60-minute session named "Morning strength session"
    When the trainee requests the workload while Reports is stopped
    Then CRM reports that Reports is unavailable after the query times out
    And the reported workload is 60 minutes and 1.00 hours

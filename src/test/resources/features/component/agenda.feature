Feature: Trainee training agenda

  Background:
    Given a signed-in trainee named Luz Castro

  @post_trainings
  Scenario: A scheduled session uses the trainer's specialization and appears in the agenda
    Given a registered trainer named Ana Rojas specializing in YOGA
    When the trainee requests a 60-minute session named "Morning Yoga" on "2026-10-15"
    Then CRM schedules the session with the trainer's specialization
    And the session appears in the trainee's agenda from "2026-10-01" through "2026-10-31"

  @post_trainings
  Scenario: A zero-minute session is rejected and the existing agenda is preserved
    Given a registered trainer named Ana Rojas specializing in YOGA
    And an existing 60-minute session named "Morning Yoga" on "2026-10-15"
    When the trainee requests a 0-minute session named "Evening Yoga" on "2026-10-20"
    Then the agenda request is rejected for field "trainingDuration" with code "Positive"
    And the rejection explains the minimum training duration
    And only the existing session remains in the agenda from "2026-10-01" through "2026-10-31"

  @get_trainee_trainings
  Scenario: An agenda date range rejects a start date after its end date
    When the trainee requests their agenda from "2026-10-31" through "2026-10-01"
    Then the agenda request is rejected for field "fromDate" with code "InvalidDateRange"
